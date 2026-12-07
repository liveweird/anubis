package ch.nokillswit.anubis.server

import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.testing.testApplication
import kotlinx.serialization.Serializable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AppTest {
    @Serializable
    private data class Sample(val name: String)

    private suspend fun problemOf(response: HttpResponse): ProblemDetail {
        assertEquals("application/problem+json", response.contentType()?.withoutParameters().toString())
        return kotlinx.serialization.json.Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())
    }

    @Test
    fun `health answers ok and is declared by the spec`() = testApplication {
        appOver()

        val response = jsonClient().get("/api/v1/health")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(HealthResponse("ok"), response.body())
    }

    @Test
    fun `the app keeps the history it was given for its routes`() = testApplication {
        var seen: Any? = null
        application {
            app(UnreadHistory)
            seen = attributes[HistoryKey]
        }

        client.get("/api/v1/health")

        assertSame(UnreadHistory, seen)
    }

    @Test
    fun `an API answer is never stored, and names no framework`() = testApplication {
        appOver()

        val response = client.get("/api/v1/health")

        assertEquals("no-store", response.headers[HttpHeaders.CacheControl])
        assertEquals("anubis", response.headers[HttpHeaders.Server])
    }

    @Test
    fun `an answer that is not JSON carries no cache rule of the API`() = testApplication {
        appOver { get("/probe/text") { call.respondText("plain") } }

        val response = client.get("/probe/text")

        assertNull(response.headers[HttpHeaders.CacheControl])
    }

    @Test
    fun `an unknown path is a 404 problem`() = testApplication {
        appOver()

        val response = client.get("/api/v1/nothing-here")

        assertEquals(HttpStatusCode.NotFound, response.status)
        val expected = ProblemDetail(title = "Not Found", status = 404, detail = "Resource not found", instance = "/api/v1/nothing-here")
        assertEquals(expected, problemOf(response))
    }

    @Test
    fun `a wrong method on a known path is a 405 problem`() = testApplication {
        appOver()

        val response = client.post("/api/v1/health")

        assertEquals(HttpStatusCode.MethodNotAllowed, response.status)
        assertEquals(405, problemOf(response).status)
    }

    @Test
    fun `a body over the ceiling is a 413 problem`() = testApplication {
        appOver { post("/probe/echo") { call.respondText(call.receive<String>()) } }

        val fits = client.post("/probe/echo") { setBody("x".repeat(MAX_REQUEST_BODY_BYTES.toInt())) }
        val over = client.post("/probe/echo") { setBody("x".repeat(MAX_REQUEST_BODY_BYTES.toInt() + 1)) }

        assertEquals(HttpStatusCode.OK, fits.status)
        assertEquals(HttpStatusCode.PayloadTooLarge, over.status)
        assertEquals("Request body exceeds the size limit", problemOf(over).detail)
    }

    @Test
    fun `a body that does not decode is a 400 problem that names no class`() = testApplication {
        appOver { post("/probe/sample") { call.respond(call.receive<Sample>()) } }

        val response = client.post("/probe/sample") {
            contentType(ContentType.Application.Json)
            setBody("""{"name": 5""")
        }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        val detail = assertNotNull(problemOf(response).detail)
        assertEquals("Request is malformed or does not match the expected schema", detail)
        assertFalse("Sample" in detail || "kotlinx" in detail)
    }

    @Test
    fun `a malformed percent-escape is a 400 problem that does not echo it`() = testApplication {
        // The client refuses to send a malformed query, so the probe reads a cookie, which the server decodes lazily too.
        appOver { get("/probe/cookie") { call.respondText(call.request.cookies["c"].orEmpty()) } }

        val response = client.get("/probe/cookie") { header(HttpHeaders.Cookie, "c=%zz") }

        assertEquals(HttpStatusCode.BadRequest, response.status)
        val problem = problemOf(response)
        assertEquals("Request contains a malformed percent-encoding", problem.detail)
        assertEquals("/probe/cookie", problem.instance)
    }

    @Test
    fun `an unexpected failure is a 500 problem that does not say what failed`() = testApplication {
        appOver { get("/probe/boom") { error("secret detail of the failure") } }

        val response = client.get("/probe/boom")

        assertEquals(HttpStatusCode.InternalServerError, response.status)
        val problem = problemOf(response)
        assertEquals("An unexpected error occurred", problem.detail)
        assertFalse("secret" in response.bodyAsText())
    }

    @Test
    fun `every answer, errors included, carries the security headers`() = testApplication {
        appOver {
            get("/probe/boom") { error("x") }
            post("/probe/echo") { call.respondText(call.receive<String>()) }
        }
        val answers = listOf(
            client.get("/api/v1/health"),
            client.get("/api/v1/nothing-here"),
            client.post("/api/v1/health"),
            client.get("/probe/boom"),
            client.post("/probe/echo") { setBody("x".repeat(MAX_REQUEST_BODY_BYTES.toInt() + 1)) },
        )

        for (answer in answers) {
            val status = answer.status
            assertEquals("nosniff", answer.headers["X-Content-Type-Options"], "$status")
            assertEquals("DENY", answer.headers["X-Frame-Options"], "$status")
            assertEquals("no-referrer", answer.headers["Referrer-Policy"], "$status")
            assertEquals("geolocation=(), camera=(), microphone=(), payment=()", answer.headers["Permissions-Policy"], "$status")
            assertEquals(1, answer.headers.getAll("Content-Security-Policy")?.size, "$status")
        }
        assertTrue(answers.map { it.status.value }.containsAll(listOf(200, 404, 405, 500, 413)))
    }

    @Test
    fun `the content security policy is the pinned one`() = testApplication {
        appOver()

        val policy = client.get("/api/v1/health").headers["Content-Security-Policy"]

        assertEquals(
            "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; font-src 'self'; " +
                "connect-src 'self'; object-src 'none'; base-uri 'self'; form-action 'self'; frame-ancestors 'none'",
            policy,
        )
    }
}
