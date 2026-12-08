package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.PostgresHistory
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ServerTest {
    private val config = testConfig()

    @Test
    fun `a server listens on the loopback only, once started, and answers health`() {
        val server = Server.create(config, UnreadHistory)
        server.start(wait = false)
        try {
            val connector = runBlocking { server.engine.resolvedConnectors() }.single()
            assertEquals("127.0.0.1", connector.host)

            val response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:${connector.port}/api/v1/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString(),
            )
            assertEquals(200, response.statusCode())
            assertEquals("""{"status":"ok"}""", response.body())
            assertEquals("anubis", response.headers().firstValue("Server").orElse(""))
        } finally {
            server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
        }
    }

    @Test
    fun `a server over a web app directory serves its page, and refuses to start when the directory has none`() {
        val dir = Files.createTempDirectory("server-test-web")
        try {
            assertFailsWith<ConfigException> { Server.create(config.copy(webStaticDir = dir), UnreadHistory) }

            dir.resolve("index.html").writeText("<html>spa</html>")
            val server = Server.create(config.copy(webStaticDir = dir), UnreadHistory)
            server.start(wait = false)
            try {
                val port = runBlocking { server.engine.resolvedConnectors() }.single().port
                val response = HttpClient.newHttpClient().send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port/runs/abc")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                assertEquals(200, response.statusCode())
                assertEquals("<html>spa</html>", response.body())
            } finally {
                server.stop(gracePeriodMillis = 0, timeoutMillis = 1_000)
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `the history opens as the report role without connecting`() {
        val history = Server.openHistory(config.copy(reportPassword = "x"))

        assertIs<PostgresHistory>(history)
        assertTrue(Server.STORE_TIMEOUTS.call.seconds >= Server.STORE_TIMEOUTS.statement.seconds)
    }

    /** What [create] logs for [config], one message per event, at WARN and above. */
    private fun warningsOfCreate(config: AppConfig): List<String> {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().also { it.start() }
        val level = root.level
        root.addAppender(appender)
        root.level = Level.TRACE
        try {
            Server.create(config, UnreadHistory)
            return appender.list.filter { it.level.isGreaterOrEqual(Level.WARN) }.map { it.formattedMessage }
        } finally {
            root.detachAppender(appender)
            root.level = level
            appender.stop()
        }
    }

    @Test
    fun `a server whose account has the default password says so once at start, and another says nothing`() {
        val withDefault = config.copy(account = Account.of(config.email, AppConfig.DEFAULT_APP_PASSWORD))

        assertEquals(listOf(Server.DEFAULT_PASSWORD_WARNING), warningsOfCreate(withDefault))
        assertEquals(emptyList(), warningsOfCreate(config))
        assertEquals(emptyList(), warningsOfCreate(config.copy(account = Account.of("someone@else.test", AppConfig.DEFAULT_APP_PASSWORD))))
        assertTrue("ANUBIS_APP_PASSWORD" in Server.DEFAULT_PASSWORD_WARNING, "the warning names the variable to set")
        assertFalse(AppConfig.DEFAULT_APP_PASSWORD in Server.DEFAULT_PASSWORD_WARNING, "and never the password")
    }
}
