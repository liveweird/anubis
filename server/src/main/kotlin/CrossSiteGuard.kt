package ch.nokillswit.anubis.server

import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod

/** The fixed answer to a cross-site request: it says what was refused, never what was sent. */
internal const val CROSS_SITE_REFUSED = "Cross-site requests are refused"

private const val FETCH_SITE = "Sec-Fetch-Site"
private const val FETCH_MODE = "Sec-Fetch-Mode"
private const val NAVIGATE = "navigate"

/** What a browser says of a request its own app (or the address bar) made; any other value is a site that is not this one's. */
private val OWN_SITE = setOf("same-origin", "none")

/**
 * Refuses a cross-site browser request before anything counts it. A browser sends `Sec-Fetch-Site` on every request and a page
 * cannot forge or drop it, so a request that carries it with any value but `same-origin` (the web app) or `none` (the address bar)
 * comes from another site's page (`same-site` and `cross-site`) and answers `403`. The rule is on the header, never on the path:
 * the router normalises a path (`//api/v1/login`, `/%61pi/v1/login` reach the routes), so a prefix test on the raw path can be
 * walked around. The one exception is a top-level navigation, `GET` with `Sec-Fetch-Mode: navigate`: a link from another site (the
 * evidence links in Toadie) opens a page of the web app, and it can neither carry the bearer token nor read the answer. A client that
 * is no browser (curl, the container's health check, the e2e suite's request client) sends none and passes. It runs before the
 * routes, so the rate-limit buckets never see a refused request: a page on another site cannot use up the one account's login
 * allowance. There is no CORS: an API answer is never readable cross-origin, and a preflight gets no `Access-Control-Allow-*`.
 */
val CrossSiteGuard = createApplicationPlugin("CrossSiteGuard") {
    onCall { call ->
        val sites = call.request.headers.getAll(FETCH_SITE) ?: return@onCall
        if (sites.all { it in OWN_SITE }) return@onCall
        val modes = call.request.headers.getAll(FETCH_MODE).orEmpty()
        val navigation = call.request.httpMethod == HttpMethod.Get && modes.isNotEmpty() && modes.all { it == NAVIGATE }
        if (!navigation) call.respondProblem(HttpStatusCode.Forbidden, CROSS_SITE_REFUSED)
    }
}
