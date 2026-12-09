package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.StoreException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.util.getOrFail

/** The oldest schema this app reads: V3 added the baseline acceptances that a result's ratchets and a pair's trend show. */
const val MIN_SCHEMA_VERSION = 3

/**
 * The fixed detail of a `503` for a store whose schema is older than [MIN_SCHEMA_VERSION]: the readiness probe's, and the read
 * routes' when a read fails on such a store. The web app tells it from the other `503`s by this exact sentence (`ProblemAlert`).
 */
const val SCHEMA_OLDER_DETAIL = "The store's schema is older than this app needs"

/** How many points of a history a request gets when it does not say. */
const val DEFAULT_HISTORY_LIMIT = 20

/**
 * The public readiness probe: `200` (status only: an anonymous caller learns no schema version) when the store answers and its schema
 * is [MIN_SCHEMA_VERSION] or later, else a `503` problem that says which of the three it is (the fixed sentences below; a store's
 * own message never reaches the caller).
 */
fun Route.readyRoutes(reads: HistoryReads) {
    // Its own per-address bucket: the one open route that takes a store connection per call.
    rateLimit(READY_BUCKET) {
        get("/api/v1/ready") {
            val version = try {
                reads.read { schemaVersion() }
            } catch (_: StoreException) {
                return@get call.respondUnavailable("The store cannot be reached")
            }
            when {
                version == null -> call.respondUnavailable("The store's schema is not migrated or not readable")
                version < MIN_SCHEMA_VERSION -> call.respondUnavailable(SCHEMA_OLDER_DETAIL)
                else -> call.respond(ReadyResponse("ok"))
            }
        }
    }
}

/**
 * The read API proper: the runs the store kept and what each result was made of. Every call goes through [reads]; a store that
 * cannot answer is a `503`, an unknown run or result a `404` (bodiless here: StatusPages gives it the problem body), a bad id or
 * paging a `400`: all three through StatusPages.
 */
fun Route.runRoutes(reads: HistoryReads) {
    get("/api/v1/runs") {
        val paging = call.parsePaging()
        val kept = reads.read { runs(paging.offset, paging.pageSize) }
        call.respond(paging.toPage(kept.items.map { it.toDto() }, kept.total))
    }
    get("/api/v1/runs/{runId}") {
        val id = call.runId()
        val run = reads.read { run(id) } ?: return@get call.respond(HttpStatusCode.NotFound)
        call.respond(run.toDto())
    }
    get("/api/v1/results/{id}") {
        val id = call.resultId()
        val detail = reads.read { result(id) } ?: return@get call.respond(HttpStatusCode.NotFound)
        call.respond(detail.toDto())
    }
    get("/api/v1/results/{id}/history") {
        val id = call.resultId()
        val limit = call.parseLimit(DEFAULT_HISTORY_LIMIT)
        // A result's own history always holds the result itself: an empty one means there is no such result.
        val points = reads.read { trend(id, limit) }
        if (points.isEmpty()) return@get call.respond(HttpStatusCode.NotFound)
        call.respond(HistoryDto(points.map { it.toDto() }))
    }
}

/**
 * Whether a failed read was the store's schema being older than this app reads (a column or table a newer migration adds is not
 * there): the schema version, asked once more, says so. A store that cannot even say its version, or says nothing, is not "old".
 */
internal suspend fun schemaIsOlder(reads: HistoryReads): Boolean =
    try {
        reads.read { schemaVersion() }?.let { it < MIN_SCHEMA_VERSION } == true
    } catch (_: StoreException) {
        false
    }

/** A `503` problem: the store cannot serve the request, in [detail]'s fixed words. */
internal suspend fun ApplicationCall.respondUnavailable(detail: String) = respondProblem(HttpStatusCode.ServiceUnavailable, detail)

private fun ApplicationCall.runId(): RunId {
    val raw = parameters.getOrFail("runId")
    return runCatching { RunId(raw) }.getOrNull() ?: throw BadInput("runId must be 1 to 128 printable ASCII characters, no space")
}

private fun ApplicationCall.resultId(): Long =
    parameters.getOrFail("id").toLongOrNull()?.takeIf { it >= 1 } ?: throw BadInput("id must be an integer of 1 or more")
