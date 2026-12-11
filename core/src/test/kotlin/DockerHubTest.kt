package ch.nokillswit.anubis

import ch.nokillswit.anubis.registry.Access
import ch.nokillswit.anubis.registry.AnswerOverBound
import ch.nokillswit.anubis.registry.DockerHubBounds
import ch.nokillswit.anubis.registry.DockerHubHosts
import ch.nokillswit.anubis.registry.HubImage
import ch.nokillswit.anubis.registry.KtorDockerHub
import ch.nokillswit.anubis.registry.RegistryException
import ch.nokillswit.anubis.registry.RequestBudget
import ch.nokillswit.anubis.registry.TagList
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Docker Hub's clients: three fixed hosts, a token that goes to one of them, bounded answers, nothing built from a repo's text. */
class DockerHubTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val node = HubImage("library", "node")
    private val token = "eyJhbGciOiJSUzI1NiJ9.eyJhY2Nlc3MiOltdfQ.c2lnbmF0dXJl"
    private val tokenAnswer = """{"token":"$token","access_token":"$token","expires_in":300,"issued_at":"2026-12-11T20:00:00Z"}"""
    private val list = """{"name":"library/node","tags":["24-alpine","24.24.0-alpine","latest"]}"""
    private val tag = """
        {"name":"24-alpine","last_updated":"2026-12-09T20:04:21.5Z","tag_last_pushed":"2026-12-09T17:50:07.290490432Z",
         "images":[{"architecture":"amd64","last_pushed":"2026-12-09T17:50:07.290490432Z"}]}
    """.trimIndent()

    private val hosts = DockerHubHosts("https://registry.test", "https://auth.test", "https://hub.test")

    private fun http(handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient =
        HttpClient(MockEngine { request -> requests += request; handler(request) }) { followRedirects = false }

    private fun hub(
        budget: RequestBudget = RequestBudget(),
        bounds: DockerHubBounds = DockerHubBounds(2048, 2048, 2048),
        handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = KtorDockerHub(http(handler), budget, hosts, bounds)

    /** The honest Hub: a token for the auth host, the list for the registry, a tag for the site. */
    private fun MockRequestHandleScope.honest(request: HttpRequestData): HttpResponseData = when (request.url.host) {
        "auth.test" -> respond(tokenAnswer, HttpStatusCode.OK)
        "registry.test" -> respond(list, HttpStatusCode.OK)
        else -> respond(tag, HttpStatusCode.OK)
    }

    /** A Hub whose token service is honest and whose registry answers with [answer]. */
    private fun listing(
        bounds: DockerHubBounds = DockerHubBounds(2048, 2048, 2048),
        answer: MockRequestHandleScope.() -> HttpResponseData,
    ) = hub(bounds = bounds) { if (it.url.host == "auth.test") respond(tokenAnswer, HttpStatusCode.OK) else answer() }

    private fun refusal(block: () -> Unit): String = assertFailsWith<RegistryException> { block() }.message.orEmpty()

    @Test
    fun `a tag list is asked of the registry with an anonymous token from the auth host, and the token goes nowhere else`() {
        val registry = hub { honest(it) }
        assertEquals(TagList(listOf("24-alpine", "24.24.0-alpine", "latest"), complete = true), registry.tags(node))
        val (auth, listing) = requests
        assertEquals(HttpMethod.Get, auth.method)
        assertEquals("auth.test", auth.url.host)
        assertEquals("/token", auth.url.encodedPath)
        assertEquals("registry.docker.io", auth.url.parameters["service"])
        assertEquals("repository:library/node:pull", auth.url.parameters["scope"])
        assertNull(auth.headers[HttpHeaders.Authorization])
        assertEquals("anubis", auth.headers[HttpHeaders.UserAgent])
        assertEquals("registry.test", listing.url.host)
        assertEquals("/v2/library/node/tags/list", listing.url.encodedPath)
        assertEquals("", listing.url.encodedQuery)
        assertEquals("Bearer $token", listing.headers[HttpHeaders.Authorization])
        assertEquals("application/json", listing.headers[HttpHeaders.Accept])
        // The token is never sent to the site, whichever question follows.
        registry.pushedAt(node, "24-alpine")
        assertEquals("hub.test", requests.last().url.host)
        assertNull(requests.last().headers[HttpHeaders.Authorization])
        assertEquals(1, requests.count { it.headers[HttpHeaders.Authorization] != null })
    }

    @Test
    fun `an answer that carries a Link to a next page is not complete, and a repository with no tags lists none`() {
        val next = headersOf(HttpHeaders.Link, "</v2/library/node/tags/list?last=x>; rel=\"next\"")
        val paged = listing { respond(list, HttpStatusCode.OK, next) }
        assertEquals(false, paged.tags(node)?.complete)
        // The Link is never followed: the list and its token are the only two requests.
        assertEquals(2, requests.size)
        val empty = listing { respond("""{"name":"x","tags":null}""", HttpStatusCode.OK) }
        assertEquals(TagList(emptyList(), complete = true), empty.tags(node))
    }

    @Test
    fun `no such public repository is null, as Docker Hub answers a list with 401, 403 or 404 and still issues the token`() {
        listOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound).forEach { status ->
            val registry = listing { respond("{}", status) }
            assertNull(registry.tags(HubImage("library", "no-such-image")), "$status")
        }
    }

    @Test
    fun `a refusal is a failure naming the host and the status, never a null and never a retry`() {
        mapOf(
            HttpStatusCode.InternalServerError to "registry.test answered 500, which is not read (no redirect is followed, no retry made)",
            HttpStatusCode.MovedPermanently to "registry.test answered 301, which is not read (no redirect is followed, no retry made)",
            HttpStatusCode.BadRequest to "registry.test answered 400, which is not read (no redirect is followed, no retry made)",
        ).forEach { (status, message) ->
            requests.clear()
            val registry = listing { respond("", status, headersOf(HttpHeaders.Location, "https://elsewhere.test/")) }
            assertEquals(message, refusal { registry.tags(node) })
            assertEquals(2, requests.size)
        }
        val limited = listing { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30")) }
        assertEquals("registry.test answered 429, it is rate limiting (retry after 30 s)", refusal { limited.tags(node) })
        val unreachable = listing { throw IOException("refused") }
        assertEquals("registry.test could not be reached (IOException)", refusal { unreachable.tags(node) })
        val notAList = listing { respond("[1]", HttpStatusCode.OK) }
        assertEquals("Docker Hub sent something that is not a tag list for library/node", refusal { notAList.tags(node) })
    }

    @Test
    fun `a token that cannot be had or cannot be put in a header fails the list, and is never in a message`() {
        val secret = "secret-token-value"
        val answers = listOf<Pair<String, MockRequestHandleScope.() -> HttpResponseData>>(
            "auth.test answered 500, which is not read (no redirect is followed, no retry made)" to
                { respond("", HttpStatusCode.InternalServerError) },
            "auth.docker.io sent no usable token" to { respond("", HttpStatusCode.NotFound) },
            "auth.docker.io sent no usable token" to { respond("""{"expires_in":300}""", HttpStatusCode.OK) },
            "auth.docker.io sent no usable token" to { respond("""{"token":"$secret bad"}""", HttpStatusCode.OK) },
            "auth.docker.io sent no usable token" to { respond("{\"token\":\"$secret\\r\\nX-Evil: 1\"}", HttpStatusCode.OK) },
            "auth.docker.io sent no usable token" to { respond("""{"token":"${"a".repeat(16 * 1024 + 1)}"}""", HttpStatusCode.OK) },
            "Docker Hub sent something that is not a token" to { respond("not json", HttpStatusCode.OK) },
        )
        answers.forEach { (message, answer) ->
            requests.clear()
            val registry = hub(bounds = DockerHubBounds(20_000, 2048, 2048)) { answer() }
            val failure = refusal { registry.tags(node) }
            assertEquals(message, failure)
            assertTrue(secret !in failure)
            // The list is never asked without a token.
            assertEquals(listOf("auth.test"), requests.map { it.url.host })
        }
    }

    @Test
    fun `a body one byte over a bound is no answer, one at the bound is read, counted in bytes`() {
        val padded = { size: Int -> list.dropLast(1) + " ".repeat(size - list.length) + "}" }
        val at = padded(2048)
        assertEquals(2048, at.toByteArray().size)
        val ok = listing { respond(at, HttpStatusCode.OK) }
        assertEquals(3, ok.tags(node)?.names?.size)
        val over = assertFailsWith<AnswerOverBound> { listing { respond(padded(2049), HttpStatusCode.OK) }.tags(node) }
        assertEquals(2048, over.limitBytes)
        val bigToken = tokenAnswer.dropLast(1) + " ".repeat(2049) + "}"
        assertFailsWith<AnswerOverBound> { hub { respond(bigToken, HttpStatusCode.OK) }.tags(node) }
        assertFailsWith<AnswerOverBound> { hub { respond(tag + " ".repeat(2048), HttpStatusCode.OK) }.pushedAt(node, "24-alpine") }
        assertNotNull(hub { respond(tag + " ".repeat(2048 - tag.length), HttpStatusCode.OK) }.pushedAt(node, "24-alpine"))
    }

    @Test
    fun `the bounds of the production client are 64 KiB for a token, 4 MiB for a list and 256 KiB for a tag`() {
        val oversize = { max: Int -> " ".repeat(max + 1) }
        val production = { handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData ->
            KtorDockerHub(http(handler), RequestBudget())
        }
        val token = assertFailsWith<AnswerOverBound> { production { respond(oversize(64 * 1024), HttpStatusCode.OK) }.tags(node) }
        assertEquals(64 * 1024, token.limitBytes)
        val list = assertFailsWith<AnswerOverBound> {
            production {
                val body = if (it.url.host == "auth.docker.io") tokenAnswer else oversize(4 * 1024 * 1024)
                respond(body, HttpStatusCode.OK)
            }.tags(node)
        }
        assertEquals("4 MiB", list.bound)
        val pushed = assertFailsWith<AnswerOverBound> {
            production { respond(oversize(256 * 1024), HttpStatusCode.OK) }.pushedAt(node, "1")
        }
        assertEquals(256 * 1024, pushed.limitBytes)
    }

    @Test
    fun `the last push of a tag is its tag_last_pushed, else its last_updated, asked of the site by namespace, name and tag`() {
        val registry = hub { respond(tag, HttpStatusCode.OK) }
        assertEquals(Instant.parse("2026-12-09T17:50:07.290490432Z"), registry.pushedAt(node, "24-alpine"))
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("hub.test", request.url.host)
        assertEquals("/v2/namespaces/library/repositories/node/tags/24-alpine", request.url.encodedPath)
        assertNull(request.headers[HttpHeaders.Authorization])
        val updated = hub { respond("""{"tag_last_pushed":null,"last_updated":"2026-12-01T10:00:00+01:00"}""", HttpStatusCode.OK) }
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), updated.pushedAt(node, "24-alpine"))
        val garbled = hub { respond("""{"tag_last_pushed":"yesterday","last_updated":"2026-12-01T10:00:00Z"}""", HttpStatusCode.OK) }
        assertEquals(Instant.parse("2026-12-01T10:00:00Z"), garbled.pushedAt(node, "24-alpine"))
    }

    @Test
    fun `no such tag is null, and a tag with no usable push time or no JSON is a failure`() {
        assertNull(hub { respond("""{"message":"not found"}""", HttpStatusCode.NotFound) }.pushedAt(node, "0.0.0"))
        val none = "Docker Hub sent no usable push time for library/node:24-alpine"
        assertEquals(none, refusal { hub { respond("{}", HttpStatusCode.OK) }.pushedAt(node, "24-alpine") })
        val garbled = hub { respond("""{"tag_last_pushed":"x","last_updated":"y"}""", HttpStatusCode.OK) }
        assertEquals(none, refusal { garbled.pushedAt(node, "24-alpine") })
        assertEquals(
            "Docker Hub sent something that is not a tag of library/node",
            refusal { hub { respond("nope", HttpStatusCode.OK) }.pushedAt(node, "24-alpine") },
        )
        assertEquals(
            "hub.test answered 503, which is not read (no redirect is followed, no retry made)",
            refusal { hub { respond("", HttpStatusCode.ServiceUnavailable) }.pushedAt(node, "24-alpine") },
        )
    }

    @Test
    fun `a name outside the grammar is never requested`() {
        val registry = hub { honest(it) }
        val bad = listOf(
            HubImage("library", "../x"),
            HubImage("../etc", "passwd"),
            HubImage("library", "a/b"),
            HubImage("Library", "node"),
            HubImage("library", "Node"),
            HubImage("library", ""),
            HubImage("", "node"),
            HubImage("library", "a b"),
            HubImage("library", "-node"),
            HubImage("library", "node-"),
            HubImage("library", "a?b"),
            HubImage("library", "a".repeat(256)),
            HubImage("a".repeat(256), "node"),
            // A long name of many separators is refused by its length before the grammar's pattern sees it (it would overflow the stack).
            HubImage("library", "a-".repeat(200_000) + "a"),
            HubImage("a-".repeat(200_000) + "a", "node"),
        )
        bad.forEach { image ->
            assertNull(registry.tags(image), "$image")
            assertNull(registry.pushedAt(image, "1.0"), "$image")
        }
        val tags = listOf("", "../x", "1 2", "1/2", ".1", "-1", "1?x=y", "a".repeat(129), "1\n2")
        tags.forEach { assertNull(registry.pushedAt(node, it), "'$it'") }
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `each question is asked once, the answer and the failure too, and a request over the budget is never sent`() {
        val registry = hub(RequestBudget(4)) { request ->
            when {
                request.url.host == "auth.test" -> respond(tokenAnswer, HttpStatusCode.OK)
                request.url.host == "registry.test" -> respond(list, HttpStatusCode.OK)
                request.url.encodedPath.endsWith("/gone") -> respond("", HttpStatusCode.NotFound)
                else -> respond("", HttpStatusCode.ServiceUnavailable)
            }
        }
        repeat(2) { assertEquals(3, registry.tags(node)?.names?.size) }
        repeat(2) { assertNull(registry.pushedAt(node, "gone")) }
        val first = assertFailsWith<RegistryException> { registry.pushedAt(node, "down") }
        val again = assertFailsWith<RegistryException> { registry.pushedAt(node, "down") }
        assertTrue(first === again, "the failure asked once is the failure kept")
        assertEquals(4, requests.size)
        assertEquals(
            "the budget of 4 registry requests is used up (asking hub.test)",
            refusal { registry.pushedAt(node, "fresh") },
        )
        assertEquals(4, requests.size)
        // What was answered before the budget ran out is still answered.
        assertEquals(3, registry.tags(node)?.names?.size)
    }

    @Test
    fun `the production client is Docker Hub's three fixed hosts, over the family's outbound client, with a budget of its own`() {
        assertNotNull(KtorDockerHub.connect(RequestBudget(KtorDockerHub.MAX_REQUESTS)))
        assertEquals("https://registry-1.docker.io", KtorDockerHub.REGISTRY)
        assertEquals("https://auth.docker.io", KtorDockerHub.AUTH)
        assertEquals("https://hub.docker.com", KtorDockerHub.HUB)
        assertEquals(300, KtorDockerHub.MAX_REQUESTS)
    }

    @Test
    fun `the production client follows no redirect, so a bearer token is never carried to where a registry points`() {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val elsewhere = AtomicInteger()
        val bearers = mutableListOf<String?>()
        server.createContext("/token") { exchange -> answer(exchange, 200, tokenAnswer) }
        server.createContext("/v2/library/node/tags/list") { exchange ->
            bearers += exchange.requestHeaders.getFirst("Authorization")
            exchange.responseHeaders.add("Location", "/elsewhere")
            answer(exchange, 302, "")
        }
        server.createContext("/elsewhere") { exchange ->
            elsewhere.incrementAndGet()
            answer(exchange, 200, list)
        }
        server.start()
        val client = KtorDockerHub.httpClient()
        try {
            val local = "http://127.0.0.1:${server.address.port}"
            val registry = KtorDockerHub(client, RequestBudget(), DockerHubHosts(local, local, local))
            assertEquals(
                "127.0.0.1 answered 302, which is not read (no redirect is followed, no retry made)",
                refusal { registry.tags(node) },
            )
            assertEquals(listOf<String?>("Bearer $token"), bearers)
            assertEquals(0, elsewhere.get())
        } finally {
            client.close()
            server.stop(0)
        }
    }

    private fun answer(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray()
        exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `a bearer token is never printed, whatever shows the access that carries it`() {
        val access = Access("secret-token-value")
        assertTrue("secret-token-value" !in access.toString(), access.toString())
        assertEquals("Access(bearer=***, missing=[404 Not Found])", access.toString())
        assertEquals("Access(bearer=none, missing=[404 Not Found])", Access().toString())
        assertTrue("secret-token-value" !in listOf(access).toString())
    }
}
