package ch.nokillswit.anubis.server

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every secured endpoint answers a uniform 401 to a caller without a valid bearer. The sweep is DRIVEN BY THE SPEC (Hammurabi's
 * `AnonymousAccessTest`, ported): every operation in documentation.yaml that does not opt out with `security: []` is probed without a
 * token, so a route that lands outside `protectedRoutes` fails here the moment its spec entry exists (and the conformance plugin
 * fails any route that lands WITHOUT a spec entry). The history is the one no route may read: a 401 never reaches a handler.
 */
class AnonymousAccessTest {
    private fun problemDetail(text: String): ProblemDetail = Json.decodeFromString(ProblemDetail.serializer(), text)

    @Test
    fun `every operation the spec secures answers 401 without a token`() = testApplication {
        appOver()
        val client = jsonClient()
        val secured = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap()
                .filter { (_, op) -> op.security?.isEmpty() != true }
                .map { (method, op) -> Triple(path, method, op) }
        }
        assertTrue(secured.size >= MIN_SECURED_OPERATIONS, "the sweep covers ${secured.size} operations: the spec shrank?")
        val leaks = mutableListOf<String>()
        for ((path, method, op) in secured) {
            val httpMethod = HttpMethod.parse(method.name)
            val response = client.request(path.replace(PATH_PARAMETER, "1")) {
                this.method = httpMethod
                if (httpMethod == HttpMethod.Post) {
                    contentType(ContentType.Application.Json)
                    setBody("{}")
                }
            }
            if (response.status != HttpStatusCode.Unauthorized) leaks += "${method.name} $path (${op.operationId}) -> ${response.status}"
        }
        assertEquals(emptyList(), leaks, "operations reachable without a token")
    }

    @Test
    fun `the open operations are exactly the probes and the sign-in`() {
        val open = OpenApiSpec.parsed.paths.flatMap { (path, item) ->
            item.readOperationsMap().filter { (_, op) -> op.security?.isEmpty() == true }.map { (_, op) -> "${op.operationId} $path" }
        }

        assertEquals(
            listOf("health /api/v1/health", "ready /api/v1/ready", "login /api/v1/login", "refresh /api/v1/refresh").sorted(),
            open.sorted(),
        )
    }

    @Test
    fun `a missing token is a 401 problem with the bearer challenge, before any 400 or 404`() = testApplication {
        appOver()
        val client = jsonClient()

        val paths = listOf(
            "/api/v1/runs?page=0",
            "/api/v1/runs/unknown-run",
            "/api/v1/results/abc",
            "/api/v1/results/1/history?limit=0",
            "/api/v1/overview",
            "/api/v1/trend?pack=BAD",
        )

        for (path in paths) {
            val response = client.get(path)

            assertEquals(HttpStatusCode.Unauthorized, response.status, path)
            assertEquals(listOf("Bearer realm=anubis"), response.headers.getAll(HttpHeaders.WWWAuthenticate), path)
            assertEquals("Missing, invalid or expired access token", problemDetail(response.bodyAsText()).detail, path)
        }
    }

    @Test
    fun `a token that is not the current access token of a live session is a 401`() = testApplication {
        appOver()
        val client = jsonClient()
        val attempts = mapOf(
            "garbage" to "Bearer not-a-token",
            "empty" to "Bearer ",
            "a lookalike" to "Bearer " + "A".repeat(43),
            "another scheme" to "Basic dXNlcjpwYXNz",
            "no scheme" to "just-a-token",
        )

        for ((name, authorization) in attempts) {
            val response = client.get("/api/v1/runs") { header(HttpHeaders.Authorization, authorization) }

            assertEquals(HttpStatusCode.Unauthorized, response.status, name)
        }
    }

    private companion object {
        /** `{id}`-style template segments; every id becomes `1`: authentication runs before any lookup. */
        val PATH_PARAMETER = Regex("\\{[^}]+}")

        /** The secured surface today: the six reads (runs, results, overview, trend) and the logout. Raise it with growth. */
        const val MIN_SECURED_OPERATIONS = 10
    }
}
