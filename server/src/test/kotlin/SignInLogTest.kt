package ch.nokillswit.anubis.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import org.slf4j.LoggerFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the sign-in writes to the log: the events an operator needs, and none of the secrets a caller sends or is given. */
class SignInLogTest {
    private fun capture(): ListAppender<ILoggingEvent> {
        val root = LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger
        return ListAppender<ILoggingEvent>().also {
            it.start()
            root.addAppender(it)
            root.level = Level.TRACE
        }
    }

    private fun release(appender: ListAppender<ILoggingEvent>) {
        (LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME) as Logger).detachAppender(appender)
        appender.stop()
    }

    private fun ListAppender<ILoggingEvent>.everything(): String = list.joinToString("\n") { event ->
        val arguments = event.argumentArray?.joinToString().orEmpty()
        listOf(event.formattedMessage, event.message, arguments, ThrowableProxyUtil.asString(event.throwableProxy)).joinToString(" | ")
    }

    private suspend fun HttpClient.post(path: String, json: String, token: String? = null) =
        post(path) {
            contentType(ContentType.Application.Json)
            token?.let { header(HttpHeaders.Authorization, "Bearer $it") }
            setBody(json)
        }

    @Test
    fun `sign-ins, failures, locks, refreshes and sign-outs are logged and no secret ever is`() = testApplication {
        val auth = TestSignIn()
        appOver(FakeHistory(), auth.signIn)
        val client = jsonClient()
        val typedAsEmail = "my-password-typed-in-the-wrong-box"
        val wrongPassword = "wrong-password-hunter2"
        val appender = capture()
        try {
            repeat(LOCKOUT_THRESHOLD) { client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$wrongPassword"}""") }
            client.post("/api/v1/login", """{"email": "$typedAsEmail", "password": "x"}""")
            client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$TEST_PASSWORD"}""")
            auth.clock.advanceSeconds(900)
            val first = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$TEST_PASSWORD"}""").body<LoginResponse>()
            val second = client.post("/api/v1/refresh", """{"refreshToken": "${first.refreshToken}"}""").body<LoginResponse>()
            client.post("/api/v1/refresh", """{"refreshToken": "${first.refreshToken}"}""")
            auth.clock.advanceSeconds(61)
            client.post("/api/v1/refresh", """{"refreshToken": "${first.refreshToken}"}""")
            client.post("/api/v1/refresh", """{"refreshToken": "never-issued-refresh-token"}""")
            val third = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$TEST_PASSWORD"}""").body<LoginResponse>()
            client.post("/api/v1/logout", "", third.token)

            val text = appender.everything()

            for (secret in listOf(
                TEST_PASSWORD, wrongPassword, typedAsEmail, TEST_EMAIL, "never-issued-refresh-token",
                first.token, first.refreshToken, second.token, second.refreshToken, third.token, third.refreshToken,
            )) {
                assertTrue(secret !in text, "the log must not carry $secret")
            }
            for (line in listOf(
                "sign-in: failed (wrong_password)",
                "sign-in: failed (unknown_email)",
                "sign-in: locked for 900 s after 5 failures in a row",
                "sign-in: refused (locked)",
                "sign-in: ok",
                "refresh: a retired token came back inside its grace, another pair issued",
                "refresh: not accepted (replayed)",
                "refresh: not accepted (unknown)",
                "sign-out: the session ended",
            )) {
                assertTrue(line in text, "the log must say '$line' but says:\n$text")
            }
            assertEquals(1, appender.list.count { "sign-in: locked" in it.formattedMessage })
        } finally {
            release(appender)
        }
    }
}
