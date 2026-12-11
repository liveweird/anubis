package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.registry.AnswerOverBound
import ch.nokillswit.anubis.registry.KtorMavenCentral
import ch.nokillswit.anubis.registry.KtorNpmRegistry
import ch.nokillswit.anubis.registry.MavenModule
import ch.nokillswit.anubis.registry.NpmPackument
import ch.nokillswit.anubis.registry.RegistryException
import ch.nokillswit.anubis.registry.RequestBudget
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
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.Instant
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegistriesTest {
    private val requests = mutableListOf<HttpRequestData>()
    private val netty = MavenModule("io.netty", "netty-bom")
    private val metadata = """
        <?xml version="1.0" encoding="UTF-8"?>
        <metadata>
          <groupId>io.netty</groupId>
          <artifactId>netty-bom</artifactId>
          <versioning>
            <latest>4.2.21.Final</latest>
            <versions>
              <version>4.2.19.Final</version>
              <version>4.2.20.Final</version>
              <version>4.2.21.Final</version>
              <version>4.3.0.Beta1</version>
            </versions>
            <lastUpdated>20261201101530</lastUpdated>
          </versioning>
        </metadata>
    """.trimIndent()

    /** A client of the production flags (no redirect followed) whose every answer comes from [handler]; requests are kept. */
    private fun http(handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient =
        HttpClient(MockEngine { request -> requests += request; handler(request) }) { followRedirects = false }

    private fun central(
        budget: RequestBudget = RequestBudget(),
        maxBytes: Int = 2048,
        handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = KtorMavenCentral(http(handler), budget, "https://central.test/maven2", maxBytes)

    private fun npm(
        budget: RequestBudget = RequestBudget(),
        maxBytes: Int = 4096,
        handler: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) = KtorNpmRegistry(http(handler), budget, "https://npm.test", maxBytes)

    private fun refusal(block: () -> Unit): String = assertFailsWith<RegistryException> { block() }.message.orEmpty()

    @Test
    fun `the versions of a module come from its metadata, asked of the layout path with the registry headers and no credentials`() {
        val maven = central { respond(metadata, HttpStatusCode.OK) }
        assertEquals(listOf("4.2.19.Final", "4.2.20.Final", "4.2.21.Final", "4.3.0.Beta1"), maven.versions(netty))
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("/maven2/io/netty/netty-bom/maven-metadata.xml", request.url.encodedPath)
        assertEquals("central.test", request.url.host)
        assertEquals("application/xml", request.headers[HttpHeaders.Accept])
        assertEquals("anubis", request.headers[HttpHeaders.UserAgent])
        assertNull(request.headers[HttpHeaders.Authorization])
    }

    @Test
    fun `no such module, or metadata that lists no version, is null`() {
        assertNull(central { respond("", HttpStatusCode.NotFound) }.versions(netty))
        val empty = "<metadata><versioning><versions></versions></versioning></metadata>"
        assertNull(central { respond(empty, HttpStatusCode.OK) }.versions(netty))
        assertNull(central { respond("<metadata></metadata>", HttpStatusCode.OK) }.versions(netty))
    }

    @Test
    fun `a version's release time is the Last-Modified of its pom, read with a HEAD`() {
        val stamp = headersOf(HttpHeaders.LastModified, "Tue, 02 Dec 2025 10:15:30 GMT")
        val maven = central { respond("", HttpStatusCode.OK, stamp) }
        assertEquals(Instant.parse("2025-12-02T10:15:30Z"), maven.publishedAt(netty, "4.2.20.Final"))
        val request = requests.single()
        assertEquals(HttpMethod.Head, request.method)
        assertEquals("/maven2/io/netty/netty-bom/4.2.20.Final/netty-bom-4.2.20.Final.pom", request.url.encodedPath)
        // A Gradle plugin's marker is an artifact of its own, under the id's directories.
        val marker = MavenModule("org.jetbrains.kotlin.jvm", "org.jetbrains.kotlin.jvm.gradle.plugin")
        assertEquals(Instant.parse("2025-12-02T10:15:30Z"), maven.publishedAt(marker, "2.5.0"))
        assertEquals(
            "/maven2/org/jetbrains/kotlin/jvm/org.jetbrains.kotlin.jvm.gradle.plugin" +
                "/2.5.0/org.jetbrains.kotlin.jvm.gradle.plugin-2.5.0.pom",
            requests.last().url.encodedPath,
        )
    }

    @Test
    fun `no such version is null, and a pom without a usable Last-Modified is a failure`() {
        assertNull(central { respond("", HttpStatusCode.NotFound) }.publishedAt(netty, "9.9.9"))
        val missing = "Central sent no usable Last-Modified for io.netty:netty-bom:4.2.20.Final"
        assertEquals(missing, refusal { central { respond("", HttpStatusCode.OK) }.publishedAt(netty, "4.2.20.Final") })
        val garbled = central { respond("", HttpStatusCode.OK, headersOf(HttpHeaders.LastModified, "yesterday")) }
        assertEquals(missing, refusal { garbled.publishedAt(netty, "4.2.20.Final") })
    }

    @Test
    fun `a refusal is a failure naming the host and the status, never a null and never a retry`() {
        mapOf(
            HttpStatusCode.InternalServerError to "central.test answered 500, which is not read (no redirect is followed, no retry made)",
            HttpStatusCode.ServiceUnavailable to "central.test answered 503, which is not read (no redirect is followed, no retry made)",
            HttpStatusCode.MovedPermanently to "central.test answered 301, which is not read (no redirect is followed, no retry made)",
            HttpStatusCode.Forbidden to "central.test answered 403, which is not read (no redirect is followed, no retry made)",
        ).forEach { (status, message) ->
            requests.clear()
            val maven = central { respond("", status, headersOf(HttpHeaders.Location, "https://elsewhere.test/")) }
            assertEquals(message, refusal { maven.versions(netty) })
            assertEquals(1, requests.size)
        }
        val limited = { header: String? ->
            val headers = header?.let { headersOf(HttpHeaders.RetryAfter, it) } ?: headersOf()
            refusal { central { respond("", HttpStatusCode.TooManyRequests, headers) }.versions(netty) }
        }
        assertEquals("central.test answered 429, it is rate limiting (retry after 30 s)", limited("30"))
        assertEquals("central.test answered 429, it is rate limiting", limited("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertEquals("central.test answered 429, it is rate limiting", limited(null))
        val unreachable = central { throw IOException("refused") }
        assertEquals("central.test could not be reached (IOException)", refusal { unreachable.versions(netty) })
    }

    @Test
    fun `a body one byte over the bound is no answer, not a missing module, and one at the bound is read, counted in bytes`() {
        val padded = { size: Int -> metadata.replace("</metadata>", "<!--${"x".repeat(size - metadata.length - 7)}--></metadata>") }
        val atBound = padded(2048)
        assertEquals(2048, atBound.toByteArray().size)
        assertEquals(4, central { respond(atBound, HttpStatusCode.OK) }.versions(netty)?.size)
        val over = assertFailsWith<AnswerOverBound> { central { respond(padded(2049), HttpStatusCode.OK) }.versions(netty) }
        assertEquals(2048, over.limitBytes)
        assertEquals("2048 bytes", over.bound)
        assertEquals("the answer is over the 2048 bytes bound", over.message)
        assertEquals("2 MiB", AnswerOverBound(2 * 1024 * 1024).bound)
        assertEquals("the answer is over the 64 MiB bound", AnswerOverBound(64 * 1024 * 1024).message)
        // Bytes, not characters: 1024 two-byte characters are 2048 bytes, one more is over.
        val wide = { count: Int -> "<versions><version>1.0</version></versions><!--${"é".repeat(count)}-->" }
        val bound = wide(1000).toByteArray().size
        assertEquals(listOf("1.0"), central(maxBytes = bound) { respond(wide(1000), HttpStatusCode.OK) }.versions(netty))
        assertFailsWith<AnswerOverBound> { central(maxBytes = bound) { respond(wide(1001), HttpStatusCode.OK) }.versions(netty) }
    }

    @Test
    fun `a coordinate outside the grammar is never requested`() {
        val maven = central { respond(metadata, HttpStatusCode.OK, headersOf(HttpHeaders.LastModified, "Tue, 02 Dec 2025 10:15:30 GMT")) }
        val bad = listOf(
            MavenModule("../etc", "passwd"),
            MavenModule("a/b", "c"),
            MavenModule("a..b", "c"),
            MavenModule("", "c"),
            MavenModule("io.netty", ".."),
            MavenModule("io.netty", "a/b"),
            MavenModule("io.netty", ""),
            MavenModule("io.netty", "a b"),
            MavenModule("a".repeat(215), "c"),
            MavenModule("io.netty", "a".repeat(215)),
            // A long name of many segments is refused by its length before the grammar's pattern sees it (it would overflow the stack).
            MavenModule("a.".repeat(200_000) + "a", "c"),
            MavenModule("io.netty", "a-".repeat(200_000) + "a"),
        )
        bad.forEach { module ->
            assertNull(maven.versions(module), "$module")
            assertNull(maven.publishedAt(module, "1.0"), "$module")
        }
        listOf("", "../x", "1 2", "1/2", ".1", "1".repeat(215)).forEach { assertNull(maven.publishedAt(netty, it), "'$it'") }
        assertEquals(emptyList(), requests)
    }

    @Test
    fun `each question is asked once, the answer and the failure too, and a request over the budget is never sent`() {
        val maven = central(RequestBudget(3)) { request ->
            when {
                request.url.encodedPath.contains("netty-bom") -> respond(metadata, HttpStatusCode.OK)
                request.url.encodedPath.contains("gone") -> respond("", HttpStatusCode.NotFound)
                else -> respond("", HttpStatusCode.ServiceUnavailable)
            }
        }
        repeat(2) { assertEquals(4, maven.versions(netty)?.size) }
        repeat(2) { assertNull(maven.versions(MavenModule("a.b", "gone"))) }
        val first = assertFailsWith<RegistryException> { maven.versions(MavenModule("a.b", "down")) }
        val again = assertFailsWith<RegistryException> { maven.versions(MavenModule("a.b", "down")) }
        assertEquals("central.test answered 503, which is not read (no redirect is followed, no retry made)", first.message)
        assertTrue(first === again, "the failure asked once is the failure kept")
        assertEquals(3, requests.size)
        assertEquals(
            "the budget of 3 registry requests is used up (asking central.test)",
            refusal { maven.versions(MavenModule("a.b", "fresh")) },
        )
        assertEquals(3, requests.size)
        // What was answered before the budget ran out is still answered.
        assertEquals(4, maven.versions(netty)?.size)
    }

    @Test
    fun `the budget is shared by the clients it is given to, and is at least one request`() {
        val budget = RequestBudget(2)
        val maven = central(budget) { respond(metadata, HttpStatusCode.OK) }
        val registry = npm(budget) { respond("{}", HttpStatusCode.OK) }
        assertEquals(4, maven.versions(netty)?.size)
        assertNotNull(registry.packument("react"))
        assertEquals("the budget of 2 registry requests is used up (asking npm.test)", refusal { registry.packument("vite") })
        assertEquals(1_000, RequestBudget.DEFAULT_MAX)
        assertEquals("a request budget is at least 1", assertFailsWith<IllegalArgumentException> { RequestBudget(0) }.message)
    }

    private val packument = """
        {
          "name": "vite",
          "dist-tags": { "latest": "8.4.1", "next": "9.0.0-beta.1" },
          "versions": { "8.4.1": { "name": "vite", "version": "8.4.1" } },
          "time": {
            "created": "2020-04-21T15:51:27.254Z",
            "modified": "2026-11-20T09:00:00.000Z",
            "8.4.0": "2026-11-01T10:00:00.000Z",
            "8.4.1": "2026-11-20T08:59:59.500Z",
            "9.0.0-beta.1": "not a time",
            "0.0.1": 5,
            "unpublished": { "time": "2020-01-01T00:00:00.000Z", "versions": ["0.0.1"] }
          }
        }
    """.trimIndent()

    @Test
    fun `a packument gives the latest dist-tag and when each version was published, asked with the plain name`() {
        val registry = npm { respond(packument, HttpStatusCode.OK) }
        assertEquals(
            NpmPackument(
                "8.4.1",
                mapOf("8.4.0" to Instant.parse("2026-11-01T10:00:00Z"), "8.4.1" to Instant.parse("2026-11-20T08:59:59.500Z")),
            ),
            registry.packument("vite"),
        )
        val request = requests.single()
        assertEquals(HttpMethod.Get, request.method)
        assertEquals("/vite", request.url.encodedPath)
        assertEquals("application/json", request.headers[HttpHeaders.Accept])
        assertEquals("anubis", request.headers[HttpHeaders.UserAgent])
        assertNull(request.headers[HttpHeaders.Authorization])
        // A scoped name keeps its @ and sends the slash as %2F.
        registry.packument("@types/node")
        assertEquals("/@types%2Fnode", requests.last().url.encodedPath)
    }

    @Test
    fun `a packument without tags or times is empty, a latest that is no string is none, and what is not a packument is a failure`() {
        assertEquals(NpmPackument(null, emptyMap()), npm { respond("{}", HttpStatusCode.OK) }.packument("a"))
        assertEquals(NpmPackument(null, emptyMap()), npm { respond("""{"dist-tags":{"latest":{}}}""", HttpStatusCode.OK) }.packument("a"))
        assertNull(npm { respond("{}", HttpStatusCode.NotFound) }.packument("a"))
        listOf("not json", "[]", """{"time": []}""").forEach { body ->
            val registry = npm { respond(body, HttpStatusCode.OK) }
            assertEquals("npm sent something that is not a packument for a", refusal { registry.packument("a") })
        }
    }

    @Test
    fun `an npm refusal is a failure, a body over the bound is null, and a bad name is never requested`() {
        assertEquals(
            "npm.test answered 502, which is not read (no redirect is followed, no retry made)",
            refusal { npm { respond("", HttpStatusCode.BadGateway) }.packument("a") },
        )
        assertEquals(
            "npm.test answered 429, it is rate limiting (retry after 5 s)",
            refusal { npm { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "5")) }.packument("a") },
        )
        val body = "{" + " ".repeat(4094) + "}"
        assertEquals(NpmPackument(null, emptyMap()), npm { respond(body, HttpStatusCode.OK) }.packument("a"))
        assertEquals(4096, assertFailsWith<AnswerOverBound> { npm { respond(body + " ", HttpStatusCode.OK) }.packument("a") }.limitBytes)
        // The failure is remembered: one request, whoever asks again.
        requests.clear()
        val big = npm { respond(body + " ", HttpStatusCode.OK) }
        repeat(2) { assertFailsWith<AnswerOverBound> { big.packument("a") } }
        assertEquals(1, requests.size)
        requests.clear()
        val registry = npm { respond(packument, HttpStatusCode.OK) }
        val bad = listOf("", "a b", "../x", "@scope", "@/x", "@a/b/c", "a/b", "-a", ".a", "a".repeat(215))
        bad.forEach { assertNull(registry.packument(it), "'$it'") }
        assertEquals(emptyList(), requests)
        repeat(2) { registry.packument("vite") }
        assertEquals(1, requests.size)
    }

    @Test
    fun `the production clients are built over the family's outbound client`() {
        assertNotNull(KtorMavenCentral.connect(RequestBudget()))
        assertNotNull(KtorNpmRegistry.connect(RequestBudget()))
        assertEquals("https://repo1.maven.org/maven2", KtorMavenCentral.CENTRAL)
        assertEquals("https://registry.npmjs.org", KtorNpmRegistry.REGISTRY)
    }

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
        return out.toByteArray()
    }

    @Test
    fun `the production client asks for gzip, and the bound counts what a gzip body unpacks to`() {
        // Loopback only and in-process: the real OkHttp client talks to it, so that the bound is pinned on decoded bytes.
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val encodings = mutableListOf<String?>()
        var serveHuge = false
        server.createContext("/maven2/io/netty/netty-bom/maven-metadata.xml") { exchange ->
            encodings += exchange.requestHeaders.getFirst("Accept-Encoding")
            val body = gzip(if (serveHuge) metadata + " ".repeat(8192) else metadata)
            exchange.responseHeaders.add("Content-Encoding", "gzip")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val client = KtorGitHub.httpClient()
        try {
            val base = "http://127.0.0.1:${server.address.port}/maven2"
            assertEquals(4, KtorMavenCentral(client, RequestBudget(), base).versions(netty)?.size)
            assertTrue(encodings.single().orEmpty().contains("gzip"), "$encodings")
            // 8 KiB of spaces packs to a few bytes: under the bound packed, over it unpacked.
            serveHuge = true
            val bound = metadata.length + 1024
            assertTrue(gzip(metadata + " ".repeat(8192)).size < bound)
            assertFailsWith<AnswerOverBound> { KtorMavenCentral(client, RequestBudget(), base, bound).versions(netty) }
        } finally {
            client.close()
            server.stop(0)
        }
    }
}
