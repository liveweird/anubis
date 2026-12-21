package ch.nokillswit.anubis.server

import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.routing.get
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The body limit's exception inside a [BadRequestException]: what Ktor throws when an oversized stream is cut before the decoder's
 * first read. Which of the two a request gets is a race inside Ktor, so the wrapped one is built here; [AuthRoutesTest] forces the
 * race on the routes.
 */
class BodyLimitTest {
    private val limit = PayloadTooLargeException(MAX_REQUEST_BODY_BYTES)

    @Test
    fun `the limit's exception is found at any depth of the causes, and nothing else is taken for it`() {
        assertSame(limit, BadRequestException("no body", limit).tooLarge())
        assertSame(limit, BadRequestException("no body", IllegalStateException(limit)).tooLarge())
        assertNull(BadRequestException("no body", IllegalStateException("not JSON")).tooLarge())
        assertNull(BadRequestException("no body").tooLarge())
    }

    @Test
    fun `a route that forgives an unreadable body still fails on one over the ceiling`() {
        assertSame(limit, assertFailsWith<PayloadTooLargeException> { BadRequestException("no body", limit).rethrowTooLarge() })
        BadRequestException("no body").rethrowTooLarge()
    }

    @Test
    fun `a bad request the ceiling caused is a 413 problem`() = testApplication {
        appOver { get("/probe/cut") { throw BadRequestException("no body", limit) } }

        val response = client.get("/probe/cut")

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertEquals("Request body exceeds the size limit", Json.decodeFromString<ProblemDetail>(response.bodyAsText()).detail)
    }
}
