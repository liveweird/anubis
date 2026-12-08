package ch.nokillswit.anubis.server

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.classic.spi.ThrowableProxyUtil
import ch.qos.logback.core.read.ListAppender
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.routing.get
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

    @Test
    fun `a body that is cut off or has an unknown key never puts its password in the log`() = testApplication {
        appOver(FakeHistory(), TestSignIn().signIn)
        val client = jsonClient()
        val marker = "marker-password-d41d8cd98f00b204"
        val appender = capture()
        try {
            val truncated = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$marker""")
            val unknownKey = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$marker", "remember": true}""")
            val wrongType = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": ["$marker"]}""")
            val refresh = client.post("/api/v1/refresh", """{"refreshToken": "$marker", "extra": 1}""")

            assertEquals(listOf(400, 400, 400, 400), listOf(truncated, unknownKey, wrongType, refresh).map { it.status.value })
            assertTrue(marker !in appender.everything(), "the log must not carry the password of a body that did not decode")
        } finally {
            release(appender)
        }
    }

    @Test
    fun `a bucket that rejects says so once a minute, whatever the number of rejections, and names no address`() = testApplication {
        appOver(FakeHistory(), TestSignIn(perMinute = LOGIN_PER_MINUTE).signIn)
        val client = jsonClient()
        val appender = capture()
        try {
            repeat(LOGIN_PER_MINUTE + 5) { client.post("/api/v1/login", """{"email": "user$it@anubis.test", "password": "x"}""") }

            val lines = appender.list.map { it.formattedMessage }.filter { it.startsWith("rate limit:") }
            assertEquals(listOf("rate limit: the login bucket rejected a request (0 more since the last line)"), lines)
        } finally {
            release(appender)
        }
    }

    @Test
    fun `a sign-in past the cap of sessions says that the oldest one ended, and no token`() = testApplication {
        val auth = TestSignIn(maxSessions = 1)
        appOver(FakeHistory(), auth.signIn)
        val client = jsonClient()
        val appender = capture()
        try {
            val first = client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$TEST_PASSWORD"}""").body<LoginResponse>()
            assertTrue(appender.list.none { "sessions are live" in it.formattedMessage })
            auth.clock.advanceSeconds(1)
            client.post("/api/v1/login", """{"email": "$TEST_EMAIL", "password": "$TEST_PASSWORD"}""")

            val text = appender.everything()
            assertEquals(1, appender.list.count { "1 sessions are live already, the one issued longest ago ended" in it.formattedMessage })
            assertTrue(first.token !in text && first.refreshToken !in text)
        } finally {
            release(appender)
        }
    }

    @Test
    fun `a 429 that no bucket produced is logged as the unknown bucket`() = testApplication {
        appOver(FakeHistory(), TestSignIn().signIn) { get("/probe/busy") { call.respond(HttpStatusCode.TooManyRequests) } }
        val appender = capture()
        try {
            client.get("/probe/busy")

            val lines = appender.list.map { it.formattedMessage }.filter { it.startsWith("rate limit:") }
            assertEquals(listOf("rate limit: the unknown bucket rejected a request (0 more since the last line)"), lines)
        } finally {
            release(appender)
        }
    }
}
