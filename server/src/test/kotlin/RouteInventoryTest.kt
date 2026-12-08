package ch.nokillswit.anubis.server

import io.ktor.http.HttpMethod
import io.ktor.server.auth.AuthenticationRouteSelector
import io.ktor.server.routing.HttpMethodRouteSelector
import io.ktor.server.routing.PathSegmentConstantRouteSelector
import io.ktor.server.routing.PathSegmentParameterRouteSelector
import io.ktor.server.routing.Route
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The routes the app really registers (Ktor's route tree, not what a test happens to call) against the two documents that describe
 * them: the spec lists every `/api/` route and no other, and what is reachable without the bearer provider is exactly the open list.
 * A route added outside `protectedRoutes`, or without a spec entry, fails here at once.
 */
class RouteInventoryTest {
    private data class Endpoint(val method: String, val path: String, val secured: Boolean) {
        override fun toString() = "$method $path"
    }

    private fun endpoints(route: Route, path: String = "", secured: Boolean = false): List<Endpoint> {
        val selector = route.selector
        val here = when (selector) {
            is PathSegmentConstantRouteSelector -> "$path/${selector.value}"
            is PathSegmentParameterRouteSelector -> "$path/{${selector.name}}"
            else -> path
        }
        val under = secured || selector is AuthenticationRouteSelector
        val own = (selector as? HttpMethodRouteSelector)?.let { listOf(Endpoint(it.method.value, path, under)) }.orEmpty()
        return own + route.children.flatMap { endpoints(it, here, under) }
    }

    private fun registered(): List<Endpoint> {
        var root: Route? = null
        testApplication {
            appOver { root = this }
            startApplication()
        }
        return endpoints(checkNotNull(root) { "the routing was never built" })
    }

    private val open = setOf(
        "GET /api/v1/health",
        "GET /api/v1/ready",
        "POST /api/v1/login",
        "POST /api/v1/refresh",
    )

    @Test
    fun `every API route is in the spec and the spec has no operation the app does not serve`() {
        val routes = registered().filter { it.path.startsWith("/api/") }.map { it.toString() }
        val spec = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().keys.map { "${HttpMethod.parse(it.name).value} $path" }
        }

        assertTrue(routes.size >= MIN_ROUTES, "the walk found only ${routes.size} routes: did the tree change shape? $routes")
        assertEquals(spec.sorted(), routes.sorted())
    }

    @Test
    fun `no route is open but the probes and the sign-in, and every other is behind the bearer provider`() {
        val routes = registered()

        assertEquals(open, routes.filterNot { it.secured }.map { it.toString() }.toSet())
        assertEquals(routes.size - open.size, routes.count { it.secured })
        assertTrue(routes.none { it.path == "/api/v1/logout" && !it.secured })
    }

    private companion object {
        /** Health, ready, login, refresh, logout and the four reads. */
        const val MIN_ROUTES = 9
    }
}
