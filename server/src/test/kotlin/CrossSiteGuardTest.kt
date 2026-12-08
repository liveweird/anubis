package ch.nokillswit.anubis.server

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val FETCH_SITE = "Sec-Fetch-Site"

class CrossSiteGuardTest {
    private suspend fun problem(response: HttpResponse): ProblemDetail =
        Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())

    private suspend fun HttpClient.login(site: String?, email: String = TEST_EMAIL) = post("/api/v1/login") {
        contentType(ContentType.Application.Json)
        site?.let { header(FETCH_SITE, it) }
        setBody(LoginRequest(email, "x"))
    }

    @Test
    fun `a request another site's page made is a 403 with fixed words, before authentication or any lookup`() = testApplication {
        appOver()
        val client = jsonClient()

        for (site in listOf("cross-site", "same-site", "", "Same-Origin", "garbage")) {
            for (path in listOf("/api/v1/runs?page=0", "/api/v1/runs/x", "/api/v1/results/abc/history", "/api/v1/health")) {
                val response = client.get(path) { header(FETCH_SITE, site) }

                assertEquals(HttpStatusCode.Forbidden, response.status, "$site $path")
                assertEquals(CROSS_SITE_REFUSED, problem(response).detail, "$site $path")
                assertEquals("application/problem+json", response.headers[HttpHeaders.ContentType]?.substringBefore(';'))
                assertEquals("nosniff", response.headers["X-Content-Type-Options"], "the security headers ride a refusal too")
            }
        }
    }

    @Test
    fun `the sign-in and the sign-out are refused to another site too`() = testApplication {
        appOver()
        val client = jsonClient()

        assertEquals(HttpStatusCode.Forbidden, client.login("cross-site").status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/v1/refresh") { header(FETCH_SITE, "same-site") }.status)
        assertEquals(HttpStatusCode.Forbidden, client.post("/api/v1/logout") { header(FETCH_SITE, "cross-site") }.status)
    }

    @Test
    fun `the web app's own requests, the address bar and a client that is no browser pass`() = testApplication {
        appOver(FakeHistory(), TestSignIn().signIn)
        val client = jsonClient()

        for (site in listOf("same-origin", "none", null)) {
            assertEquals(HttpStatusCode.OK, client.get("/api/v1/health") { site?.let { header(FETCH_SITE, it) } }.status, "$site")
            assertEquals(HttpStatusCode.Unauthorized, client.login(site).status, "$site")
        }
    }

    @Test
    fun `one value that is not the app's own is enough to refuse`() = testApplication {
        appOver()
        val client = jsonClient()

        val response = client.get("/api/v1/health") {
            header(FETCH_SITE, "same-origin")
            header(FETCH_SITE, "cross-site")
        }

        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `only the API is guarded`() = testApplication {
        appOver { get("/probe/page") { call.respondText("page") } }

        assertEquals(HttpStatusCode.OK, client.get("/probe/page") { header(FETCH_SITE, "cross-site") }.status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api") { header(FETCH_SITE, "cross-site") }.status)
    }

    @Test
    fun `a refused request is counted against no bucket`() = testApplication {
        appOver(FakeHistory(), TestSignIn(perMinute = LOGIN_PER_MINUTE).signIn)
        val client = jsonClient()

        repeat(3 * LOGIN_PER_MINUTE) { assertEquals(HttpStatusCode.Forbidden, client.login("cross-site").status) }
        repeat(3 * READY_PER_MINUTE) {
            assertEquals(HttpStatusCode.Forbidden, client.get("/api/v1/ready") { header(FETCH_SITE, "cross-site") }.status)
        }

        repeat(LOGIN_PER_MINUTE) { assertEquals(HttpStatusCode.Unauthorized, client.login(null, "user$it@anubis.test").status, "$it") }
        assertEquals(HttpStatusCode.OK, client.get("/api/v1/ready").status)
    }

    @Test
    fun `a CORS preflight is answered with no Access-Control header, from any site`() = testApplication {
        appOver(FakeHistory(), TestSignIn().signIn)

        for (path in listOf("/api/v1/runs", "/api/v1/login", "/api/v1/health", "/api/v1/nowhere")) {
            for (site in listOf(null, "cross-site")) {
                val response = client.options(path) {
                    header(HttpHeaders.Origin, "https://evil.example")
                    header(HttpHeaders.AccessControlRequestMethod, "POST")
                    header(HttpHeaders.AccessControlRequestHeaders, "authorization, content-type")
                    site?.let { header(FETCH_SITE, it) }
                }

                val cors = response.headers.names().filter { it.startsWith("Access-Control-", ignoreCase = true) }
                assertEquals(emptyList(), cors, "$path $site")
                assertTrue(response.status.value >= 400, "$path $site -> ${response.status}")
            }
        }
    }

    @Test
    fun `a call that sends an Origin gets no Access-Control header either`() = testApplication {
        appOver(FakeHistory(), TestSignIn().signIn)

        val response = client.get("/api/v1/health") { header(HttpHeaders.Origin, "https://evil.example") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(emptyList(), response.headers.names().filter { it.startsWith("Access-Control-", ignoreCase = true) })
    }
}
