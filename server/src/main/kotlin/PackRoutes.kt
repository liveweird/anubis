package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.engine.PackCatalogue
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.store.StoreException
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.util.getOrFail

/**
 * The catalogue pages (M2-9b): the pack versions this release ships, from [catalogue] (core's manifests, the same ones `anubis`
 * runs), and for each the rules that adopted it. "Adopted" is read from the store, and from nothing else: the known pairs, that is
 * what Toadie's due work last listed. The catalogue itself comes from the jar, so a store that cannot answer (down, or older than
 * V4, which has no known pairs) does not take the page away: it is served with `adoptedBy` null, "unknown". An id this release
 * does not ship is a `404` (bodiless here: StatusPages gives it the problem body), whatever the id looks like.
 */
fun Route.packRoutes(reads: HistoryReads, catalogue: PackCatalogue) {
    get("/api/v1/packs") {
        val adopted = call.adoptions(reads)
        call.respond(PackListDto(catalogue.entries.map { it.toSummary(adopted?.let { rules -> rules[it.id].orEmpty() }) }))
    }
    get("/api/v1/packs/{id}") {
        val entry = catalogue.entry(call.parameters.getOrFail("id")) ?: return@get call.respond(HttpStatusCode.NotFound)
        val adopted = call.adoptions(reads)
        call.respond(entry.toDetail(adopted?.let { it[entry.id].orEmpty() }))
    }
}

/**
 * The rules each pack is adopted by, or null when the store did not answer: that is logged as other store trouble is (the request,
 * never the store's own words, which name its address) and the caller serves the catalogue without them.
 */
private suspend fun ApplicationCall.adoptions(reads: HistoryReads): Map<PackId, List<String>>? =
    try {
        reads.read { adoptions() }
    } catch (_: StoreException) {
        application.log.warn("A read of the store failed: ${request.httpMethod.value} ${request.path()}; served without the adopters")
        null
    }
