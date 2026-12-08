package ch.nokillswit.anubis.server

import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path

private const val HEALTH_PATH = "/api/v1/health"
private const val PLAIN_SCHEME = "http"

/**
 * Narrows the plain connector to the liveness probe. With an https connector configured, the plain one exists only for the
 * container's own health check (it binds the container's loopback and is never published), so it answers `GET /api/v1/health` and
 * a `404` to everything else: a sign-in, a page or any read of the store never travels over cleartext, even from inside the
 * container. A call is told apart by the connection it arrived on (`local.scheme`, which is the connector's, not a header the
 * client sends), so it holds whatever port the plain connector was given. The path is compared as it came, with no normalising:
 * anything but the exact probe path is refused. The plugin is installed only when https is configured; without it (a local
 * `:server:run`, the tests) the plain connector is the whole app.
 */
val PlainConnectorGuard = createApplicationPlugin("PlainConnectorGuard") {
    onCall { call ->
        if (call.request.local.scheme != PLAIN_SCHEME) return@onCall
        if (call.request.httpMethod == HttpMethod.Get && call.request.path() == HEALTH_PATH) return@onCall
        call.respondProblem(HttpStatusCode.NotFound, "Resource not found")
    }
}
