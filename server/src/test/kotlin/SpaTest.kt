package ch.nokillswit.anubis.server

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpaTest {
    private val page = "<html>spa</html>"

    /** A built web app in a temp dir the test removes: the page, one hashed script and style, a font, and the two un-hashed files. */
    private fun withBuiltApp(test: suspend ApplicationTestBuilder.(Path) -> Unit) {
        val dir = Files.createTempDirectory("spa-test")
        try {
            dir.resolve("index.html").writeText(page)
            dir.resolve("color-scheme.js").writeText("document.title = 'x'")
            dir.resolve("favicon.svg").writeText("<svg/>")
            dir.resolve("assets").createDirectories()
            dir.resolve("assets/index-abc123.js").writeText("console.log(1)")
            dir.resolve("assets/index-abc123.css").writeText("body{}")
            dir.resolve("assets/inter-abc123.woff2").writeText("font")
            testApplication {
                appOver(webStaticDir = dir)
                test(dir)
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun cacheControl(response: HttpResponse) = response.headers[HttpHeaders.CacheControl]

    @Test
    fun `the page is served at the root and for every address the browser's router owns, and is always revalidated`() = withBuiltApp {
        listOf(
            "/", "/login", "/runs", "/runs/abc", "/runs/abc/", "/trend", "/packs", "/packs/docs.v1", "/packs/buildtime.v0",
            "/apix", "/a/b/c",
        ).forEach { path ->
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            assertEquals(page, response.bodyAsText(), path)
            assertEquals("no-cache", cacheControl(response), "the page at $path")
        }
    }

    @Test
    fun `hashed assets are kept for a year as immutable, and the un-hashed files are revalidated`() = withBuiltApp {
        val immutable = "public, max-age=31536000, immutable"
        listOf("/assets/index-abc123.js", "/assets/index-abc123.css", "/assets/inter-abc123.woff2").forEach { path ->
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            assertEquals(immutable, cacheControl(response), path)
        }
        assertEquals("console.log(1)", client.get("/assets/index-abc123.js").bodyAsText())
        assertEquals("no-cache", cacheControl(client.get("/color-scheme.js")))
        assertEquals("no-cache", cacheControl(client.get("/favicon.svg")))
    }

    @Test
    fun `an unknown address under the API is a 404 problem and never the page, for every method`() = withBuiltApp {
        listOf("/api/v1/nope", "/api/nope", "/api/v1/runs/x/nope", "/api/", "/api").forEach { path ->
            val response = client.get(path)
            assertEquals(HttpStatusCode.NotFound, response.status, "GET $path")
            assertEquals("application/problem+json", response.headers[HttpHeaders.ContentType]?.substringBefore(';'), path)
            assertEquals("no-store", cacheControl(response), path)
            val body = response.bodyAsText()
            assertContains(body, "\"detail\":\"Resource not found\"", message = path)
            assertContains(body, "\"instance\":\"$path\"", message = path)
            assertFalse("spa" in body, "no page body on $path")
        }
        assertEquals(HttpStatusCode.NotFound, client.post("/api/v1/nope").status)
    }

    @Test
    fun `a declared API route still wins over the catch-all, and the API's answers keep their own rules`() = withBuiltApp {
        val health = client.get("/api/v1/health")

        assertEquals(HttpStatusCode.OK, health.status)
        assertEquals("""{"status":"ok"}""", health.bodyAsText())
        assertEquals("no-store", cacheControl(health))
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/v1/runs").status)
    }

    @Test
    fun `every answer of the web app carries the security headers and the strict CSP`() = withBuiltApp {
        listOf("/", "/runs/abc", "/assets/index-abc123.js", "/color-scheme.js").forEach { path ->
            val response = client.get(path)
            assertEquals(APP_CSP, response.headers["Content-Security-Policy"], path)
            assertEquals("nosniff", response.headers["X-Content-Type-Options"], path)
            assertEquals("DENY", response.headers["X-Frame-Options"], path)
        }
    }

    @Test
    fun `an answer of the API's own that is not JSON carries no web app cache rule`() = testApplication {
        val dir = Files.createTempDirectory("spa-test-probe")
        try {
            dir.resolve("index.html").writeText(page)
            appOver(webStaticDir = dir) { get("/probe/text") { call.respondText("plain") } }

            assertNull(cacheControl(client.get("/probe/text")))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `without a web app directory there is no web app, and the page's address is a 404 problem`() = testApplication {
        appOver()

        val response = client.get("/runs")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("application/problem+json", response.headers[HttpHeaders.ContentType]?.substringBefore(';'))
    }

    @Test
    fun `a directory without the page is refused, naming the variable and never the path`() {
        val dir = Files.createTempDirectory("spa-test-empty")
        try {
            val refusal = assertFailsWith<ConfigException> { Spa.require(dir) }

            assertEquals("invalid WEB_STATIC_DIR: no index.html in it", refusal.message)
            assertFalse(dir.toString() in refusal.message.orEmpty())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `a directory with the page is accepted`() {
        val dir = Files.createTempDirectory("spa-test-ok")
        try {
            dir.resolve("index.html").writeText(page)

            Spa.require(dir)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the web app's page has no inline script, which its CSP would refuse`() {
        val root = Path.of(requireNotNull(System.getProperty("repo.root")) { "repo.root is not set" })
        val html = Files.readString(root.resolve("web/index.html"))

        val scripts = Regex("<script\\b([^>]*)>(.*?)</script>", RegexOption.DOT_MATCHES_ALL).findAll(html).toList()

        assertTrue(scripts.isNotEmpty(), "the page loads its scripts")
        scripts.forEach { script ->
            assertContains(script.groupValues[1], "src=", message = "a script of the page is external")
            assertEquals("", script.groupValues[2].trim(), "a script of the page has no body")
        }
        assertFalse(Regex("\\son[a-z]+\\s*=", RegexOption.IGNORE_CASE).containsMatchIn(html), "no inline event handler")
        assertFalse(Regex("javascript:", RegexOption.IGNORE_CASE).containsMatchIn(html), "no javascript: URL")
    }
}
