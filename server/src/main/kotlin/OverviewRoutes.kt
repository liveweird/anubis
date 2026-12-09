package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** The most pairs the overview holds: a bound on what one request makes the store read and the app send. */
const val MAX_OVERVIEW_CELLS = 500

/** The most acceptances a pair's trend lists, newest first: the same bound whatever page of the results is asked for. */
const val MAX_ACCEPTANCES = 50

/** The longest repo address a trend request may name. */
const val MAX_REPO_ADDRESS = 512

private const val HTTPS = "https://"

/**
 * The cross-repo overview (the newest kept result of every repo and pack) and one pair's trend. Every call goes through [reads]; a
 * store that cannot answer is a `503`, a pair nobody kept a `404` (bodiless here: StatusPages gives it the problem body), a `repo`
 * or `pack` that is not what the operation takes a `400`, with fixed wording that never echoes the input.
 */
fun Route.overviewRoutes(reads: HistoryReads) {
    get("/api/v1/overview") {
        call.respond(reads.read { overview(MAX_OVERVIEW_CELLS) }.toDto())
    }
    get("/api/v1/trend") {
        val repo = call.repoParameter()
        val pack = call.packParameter()
        val paging = call.parsePaging()
        val kept = reads.read { pairTrend(repo, pack, paging.offset, paging.pageSize) }
        // A pair with no kept result is no pair: an empty page of a pair that has results is still a 200.
        if (kept.total == 0L) return@get call.respond(HttpStatusCode.NotFound)
        call.respond(kept.toDto(repo, pack, paging, reads.read { acceptances(repo, pack, MAX_ACCEPTANCES) }))
    }
}

/**
 * The `repo` query parameter as the repo it names. The address is the one a result's `repo` gives, kept as it came: a stored address
 * is not always canonical (`--due` stores what [RepoRef.of] made of Toadie's `repository`, and that is not idempotent), so the store
 * is asked for the raw string and a miss is a `404`. The `https://` test comes first, so nothing else (a local path) ever reaches
 * [RepoRef.of], which is only here to give the name.
 */
private fun ApplicationCall.repoParameter(): RepoRef {
    val raw = request.queryParameters.singleValue("repo") ?: throw BadInput("repo is required")
    return storedRepo(raw) ?: throw BadInput("repo must be an https:// repository address of at most $MAX_REPO_ADDRESS characters")
}

private fun storedRepo(raw: String): RepoRef? {
    if (raw.length > MAX_REPO_ADDRESS || !raw.startsWith(HTTPS) || raw.any(::isForeign)) return null
    return runCatching { RepoRef.of(raw) }.getOrNull()?.let { RepoRef(it.name, raw) }
}

/**
 * A character no stored address holds: a control character (NUL would only fail in Postgres, as a 503), the user, query and fragment
 * marks of `Targets` (`@?#`), and whitespace other than the plain space an address such as `https://github.com/acme/odd name` has.
 */
private fun isForeign(c: Char): Boolean = c.isISOControl() || c in "@?#" || (c.isWhitespace() && c != ' ')

private fun ApplicationCall.packParameter(): PackId {
    val raw = request.queryParameters.singleValue("pack") ?: throw BadInput("pack is required")
    return PackId.parse(raw) ?: throw BadInput("pack must be 1 to 64 characters of a-z 0-9 . _ -, starting with a letter or digit")
}
