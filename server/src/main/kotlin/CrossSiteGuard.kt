package ch.nokillswit.anubis.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.path

/** The fixed answer to a cross-site request to the API: it says what was refused, never what was sent. */
internal const val CROSS_SITE_REFUSED = "Cross-site requests to the API are refused"

private const val FETCH_SITE = "Sec-Fetch-Site"

/** What a browser says of a request its own app (or the address bar) made; any other value is a site that is not this one's. */
private val OWN_SITE = setOf("same-origin", "none")

/**
 * Refuses a cross-site browser request to the API before anything counts it. A browser sends `Sec-Fetch-Site` on every request and a
 * page cannot forge or drop it, so a request under `/api/` that carries it with any value but `same-origin` (the web app) or `none`
 * (the address bar) comes from another site's page (`same-site` and `cross-site`) and answers `403`. A client that is no browser
 * (curl, the container's health check, the e2e suite's request client) sends none and passes. It runs before the routes, so the
 * rate-limit buckets never see a refused request: a page on another site cannot use up the one account's login allowance.
 * There is no CORS: an API answer is never readable cross-origin, and a preflight gets no `Access-Control-Allow-*`.
 */
val CrossSiteGuard = createApplicationPlugin("CrossSiteGuard") {
    onCall { call ->
        val sites = call.request.headers.getAll(FETCH_SITE) ?: return@onCall
        if (call.request.path().startsWith("/api/") && sites.any { it !in OWN_SITE }) {
            call.respondProblem(HttpStatusCode.Forbidden, CROSS_SITE_REFUSED)
        }
    }
}
