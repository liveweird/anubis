package ch.nokillswit.anubis.server

import io.ktor.client.HttpClient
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
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import io.ktor.server.plugins.PayloadTooLargeException
import io.ktor.server.request.ApplicationReceivePipeline
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.cancel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AuthRoutesTest {
    private fun ApplicationTestBuilder.app(auth: TestSignIn = TestSignIn()): HttpClient {
        appOver(FakeHistory(), auth.signIn)
        return jsonClient()
    }

    private suspend fun HttpClient.login(email: String = TEST_EMAIL, password: String = TEST_PASSWORD): HttpResponse =
        post("/api/v1/login") {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(email, password))
        }

    private suspend fun HttpClient.refresh(refreshToken: String): HttpResponse =
        post("/api/v1/refresh") {
            contentType(ContentType.Application.Json)
            setBody(RefreshRequest(refreshToken))
        }

    private suspend fun HttpClient.logout(accessToken: String, body: String? = null, type: ContentType? = ContentType.Application.Json) =
        post("/api/v1/logout") {
            header(HttpHeaders.Authorization, "Bearer $accessToken")
            if (type != null) contentType(type)
            if (body != null) setBody(body)
        }

    private suspend fun HttpClient.runsStatus(accessToken: String): HttpStatusCode =
        get("/api/v1/runs") { header(HttpHeaders.Authorization, "Bearer $accessToken") }.status

    private suspend fun HttpClient.signIn(): LoginResponse = login().body()

    private suspend fun problem(response: HttpResponse): ProblemDetail {
        assertEquals("application/problem+json", response.contentType()?.withoutParameters().toString())
        return Json.decodeFromString(ProblemDetail.serializer(), response.bodyAsText())
    }

    // sign-in

    @Test
    fun `signing in with the account's credentials answers a pair that opens the API`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)

        val response = client.login()

        assertEquals(HttpStatusCode.OK, response.status)
        val pair = response.body<LoginResponse>()
        assertEquals(43, pair.token.length)
        assertEquals(43, pair.refreshToken.length)
        assertEquals(auth.clock.now + 900_000, pair.expiresAt)
        assertEquals(auth.clock.now + 3_600_000, pair.refreshExpiresAt)
        assertEquals(HttpStatusCode.OK, client.runsStatus(pair.token))
    }

    @Test
    fun `the email is compared without regard to case and padding`() = testApplication {
        val client = app()

        assertEquals(HttpStatusCode.OK, client.login("  OWNER@Anubis.TEST ").status)
    }

    @Test
    fun `every sign-in is a session of its own`() = testApplication {
        val client = app()

        val one = client.signIn()
        val two = client.signIn()

        assertNotEquals(one.token, two.token)
        assertEquals(HttpStatusCode.OK, client.runsStatus(one.token))
        assertEquals(HttpStatusCode.OK, client.runsStatus(two.token))
    }

    @Test
    fun `a wrong password and an unknown email get the same 401`() = testApplication {
        val client = app()

        val wrongPassword = client.login(password = "not the password")
        val unknownEmail = client.login("nobody@anubis.test", TEST_PASSWORD)

        assertEquals(HttpStatusCode.Unauthorized, wrongPassword.status)
        assertEquals(HttpStatusCode.Unauthorized, unknownEmail.status)
        assertNull(wrongPassword.headers[HttpHeaders.WWWAuthenticate])
        val expected = ProblemDetail(title = "Unauthorized", status = 401, detail = "Unknown email or password", instance = "/api/v1/login")
        assertEquals(expected, problem(wrongPassword))
        assertEquals(expected, problem(unknownEmail))
    }

    @Test
    fun `an unknown email is locked after the same five failures, with the same answer, as the account's`() = testApplication {
        val client = app()

        repeat(LOCKOUT_THRESHOLD) {
            assertEquals(HttpStatusCode.Unauthorized, client.login("ghost@anubis.test", "x").status)
            assertEquals(HttpStatusCode.Unauthorized, client.login(password = "x").status)
        }

        val ghost = client.login("ghost@anubis.test", "x")
        val owner = client.login(password = "x")
        assertEquals(HttpStatusCode.TooManyRequests, ghost.status)
        assertEquals(HttpStatusCode.TooManyRequests, owner.status)
        assertEquals(problem(ghost), problem(owner))
    }

    @Test
    fun `five failures lock the email, even for the right password, with Retry-After, until the lock ends`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        repeat(LOCKOUT_THRESHOLD) { client.login(password = "wrong") }

        val locked = client.login()

        assertEquals(HttpStatusCode.TooManyRequests, locked.status)
        assertEquals("900", locked.headers[HttpHeaders.RetryAfter])
        assertEquals("Too many failed sign-in attempts for this email - try again later", problem(locked).detail)
        auth.clock.advanceSeconds(300)
        assertEquals("600", client.login().headers[HttpHeaders.RetryAfter])
        auth.clock.advanceSeconds(600)
        assertEquals(HttpStatusCode.OK, client.login().status)
    }

    @Test
    fun `a sign-in clears the failures`() = testApplication {
        val client = app()
        repeat(LOCKOUT_THRESHOLD - 1) { client.login(password = "wrong") }

        assertEquals(HttpStatusCode.OK, client.login().status)

        repeat(LOCKOUT_THRESHOLD - 1) { assertEquals(HttpStatusCode.Unauthorized, client.login(password = "wrong").status) }
        assertEquals(HttpStatusCode.OK, client.login().status)
    }

    @Test
    fun `a throttle that tracks too many emails refuses a new one, and tells how long to wait`() = testApplication {
        val client = app(TestSignIn(maxTracked = 1))
        assertEquals(HttpStatusCode.Unauthorized, client.login("one@anubis.test", "x").status)

        val refused = client.login("two@anubis.test", "x")

        assertEquals(HttpStatusCode.TooManyRequests, refused.status)
        assertEquals("900", refused.headers[HttpHeaders.RetryAfter])
        assertEquals("Too many emails are being tracked - try again later", problem(refused).detail)
        assertEquals(HttpStatusCode.Unauthorized, client.login("one@anubis.test", "x").status, "a tracked email carries on")
    }

    @Test
    fun `a request that raced past the preflight is refused all the same, wrong password or right`() = testApplication {
        val clock = TestClock()
        val throttle = object : LoginThrottle(1, LOCKOUT_MILLIS, clock = clock::now) {
            override fun preflight(email: String): Refusal? = null
        }
        val signIn = SignIn(Account.of(TEST_EMAIL, TEST_PASSWORD), Sessions(clock::now, CountingRandom()), throttle)
        appOver(FakeHistory(), signIn)
        val client = jsonClient()
        assertEquals(HttpStatusCode.Unauthorized, client.login(password = "wrong").status)

        val wrong = client.login(password = "wrong again")
        val right = client.login()

        assertEquals(HttpStatusCode.TooManyRequests, wrong.status, "a failure while locked does not get the 401")
        assertEquals(HttpStatusCode.TooManyRequests, right.status, "the right password does not open a lock that tripped meanwhile")
    }

    @Test
    fun `the login bucket answers 429 with Retry-After once a client address used its ten a minute`() = testApplication {
        val client = app(TestSignIn(perMinute = LOGIN_PER_MINUTE))

        repeat(LOGIN_PER_MINUTE) { assertEquals(HttpStatusCode.Unauthorized, client.login("user$it@anubis.test", "x").status) }
        val throttled = client.login("user-last@anubis.test", "x")

        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)
        assertEquals("Rate limit exceeded - retry later", problem(throttled).detail)
        assertTrue(assertNotNull(throttled.headers[HttpHeaders.RetryAfter]).toLong() in 1..60)
    }

    @Test
    fun `the login bucket counts the connecting address, not the forwarding headers a caller sets`() = testApplication {
        val client = app(TestSignIn(perMinute = LOGIN_PER_MINUTE))

        repeat(LOGIN_PER_MINUTE) {
            val response = client.post("/api/v1/login") {
                contentType(ContentType.Application.Json)
                header("X-Forwarded-For", "203.0.113.$it")
                header("Forwarded", "for=198.51.100.$it")
                header("X-Real-IP", "192.0.2.$it")
                setBody(LoginRequest("user$it@anubis.test", "x"))
            }
            assertEquals(HttpStatusCode.Unauthorized, response.status)
        }
        val throttled = client.post("/api/v1/login") {
            contentType(ContentType.Application.Json)
            header("X-Forwarded-For", "203.0.113.200")
            setBody(LoginRequest("user-last@anubis.test", "x"))
        }

        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)
    }

    @Test
    fun `the refresh bucket answers 429 with Retry-After once a client address used its thirty a minute`() = testApplication {
        val client = app(TestSignIn(perMinute = REFRESH_PER_MINUTE))

        repeat(REFRESH_PER_MINUTE) { assertEquals(HttpStatusCode.Unauthorized, client.refresh("not-a-token").status) }
        val throttled = client.refresh("not-a-token")

        assertEquals(HttpStatusCode.TooManyRequests, throttled.status)
        assertTrue(assertNotNull(throttled.headers[HttpHeaders.RetryAfter]).toLong() in 1..60)
        assertEquals(HttpStatusCode.OK, client.login().status, "the buckets are separate")
    }

    @Test
    fun `a sign-in body that is missing, not JSON or the wrong shape is a 400 or 415 problem`() = testApplication {
        val client = app()

        val noBody = client.post("/api/v1/login")
        val notJson = client.post("/api/v1/login") {
            contentType(ContentType.Text.Plain)
            setBody("email=a")
        }
        val missingField = client.post("/api/v1/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email": "a@b"}""")
        }
        val broken = client.post("/api/v1/login") {
            contentType(ContentType.Application.Json)
            setBody("""{"email": """)
        }

        assertEquals(HttpStatusCode.BadRequest, noBody.status)
        assertEquals("Request body is missing or not JSON", problem(noBody).detail)
        assertEquals(HttpStatusCode.UnsupportedMediaType, notJson.status)
        assertEquals("Request body must use application/json", problem(notJson).detail)
        assertEquals(HttpStatusCode.BadRequest, missingField.status)
        assertEquals(HttpStatusCode.BadRequest, broken.status)
    }

    // refresh

    @Test
    fun `refreshing rotates the pair, and the superseded access token stops working`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        val first = client.signIn()
        auth.clock.advanceSeconds(600)

        val response = client.refresh(first.refreshToken)

        assertEquals(HttpStatusCode.OK, response.status)
        val second = response.body<LoginResponse>()
        assertEquals(auth.clock.now + 900_000, second.expiresAt)
        assertEquals(auth.clock.now + 3_600_000, second.refreshExpiresAt)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(first.token))
        assertEquals(HttpStatusCode.OK, client.runsStatus(second.token))
    }

    @Test
    fun `an expired access token is a 401 that a refresh repairs`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        val first = client.signIn()
        auth.clock.advanceSeconds(901)

        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(first.token))

        val second = client.refresh(first.refreshToken).body<LoginResponse>()
        assertEquals(HttpStatusCode.OK, client.runsStatus(second.token))
    }

    @Test
    fun `an expired refresh token is the one 401 of every refusal`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        val first = client.signIn()
        auth.clock.advanceSeconds(3_601)

        val expired = client.refresh(first.refreshToken)
        val unknown = client.refresh("not-a-token")

        assertEquals(HttpStatusCode.Unauthorized, expired.status)
        assertEquals(HttpStatusCode.Unauthorized, unknown.status)
        assertEquals(
            ProblemDetail(title = "Unauthorized", status = 401, detail = "Refresh token not accepted", instance = "/api/v1/refresh"),
            problem(expired),
        )
        assertEquals(problem(expired), problem(unknown))
    }

    @Test
    fun `a replay inside the grace gets another pair`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        val first = client.signIn()
        client.refresh(first.refreshToken)
        auth.clock.advanceSeconds(59)

        val replay = client.refresh(first.refreshToken)

        assertEquals(HttpStatusCode.OK, replay.status)
        assertEquals(HttpStatusCode.OK, client.runsStatus(replay.body<LoginResponse>().token))
    }

    @Test
    fun `a reuse after the grace is a 401 that ends the whole session`() = testApplication {
        val auth = TestSignIn()
        val client = app(auth)
        val first = client.signIn()
        val second = client.refresh(first.refreshToken).body<LoginResponse>()
        auth.clock.advanceSeconds(61)

        val reuse = client.refresh(first.refreshToken)

        assertEquals(HttpStatusCode.Unauthorized, reuse.status)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(second.token))
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(second.refreshToken).status)
        assertEquals(HttpStatusCode.OK, client.runsStatus(client.signIn().token), "the account itself is not locked out")
    }

    @Test
    fun `refresh needs no bearer and an access token is no refresh token`() = testApplication {
        val client = app()
        val pair = client.signIn()

        assertEquals(HttpStatusCode.Unauthorized, client.refresh(pair.token).status)
        assertEquals(HttpStatusCode.OK, client.refresh(pair.refreshToken).status)
    }

    // sign-out

    @Test
    fun `logging out ends the session, the access token, the refresh token and the ones they replaced`() = testApplication {
        val client = app()
        val first = client.signIn()
        val second = client.refresh(first.refreshToken).body<LoginResponse>()

        val response = client.logout(second.token)

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(second.token))
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(second.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(first.refreshToken).status)
        assertEquals(HttpStatusCode.Unauthorized, client.logout(second.token).status, "a second logout is no session")
    }

    @Test
    fun `logging out leaves the other sessions alone`() = testApplication {
        val client = app()
        val mine = client.signIn()
        val other = client.signIn()

        client.logout(mine.token)

        assertEquals(HttpStatusCode.OK, client.runsStatus(other.token))
    }

    @Test
    fun `a refresh token in the logout body ends its session too`() = testApplication {
        val client = app()
        val mine = client.signIn()
        val other = client.signIn()

        val response = client.logout(mine.token, """{"refreshToken": "${other.refreshToken}"}""")

        assertEquals(HttpStatusCode.NoContent, response.status)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(other.token))
        assertEquals(HttpStatusCode.Unauthorized, client.refresh(other.refreshToken).status)
    }

    @Test
    fun `a logout body that is empty, malformed, of another type or missing never stops the logout`() = testApplication {
        val client = app()
        val bodies = listOf(
            "" to ContentType.Application.Json,
            "{" to ContentType.Application.Json,
            """{"refreshToken": 5}""" to ContentType.Application.Json,
            "{}" to ContentType.Application.Json,
            "x=1" to ContentType.Text.Plain,
            "x=1" to null,
        )

        for ((body, type) in bodies) {
            val pair = client.signIn()

            val response = client.logout(pair.token, body, type)

            assertEquals(HttpStatusCode.NoContent, response.status, "$body / $type")
            assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(pair.token), "$body / $type")
        }
    }

    @Test
    fun `a logout body declared over the ceiling is a 413 before the route runs, and the session is left as it was`() = testApplication {
        val client = app()
        val pair = client.signIn()

        val response = client.logout(pair.token, "x".repeat(MAX_REQUEST_BODY_BYTES.toInt() + 1))

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertEquals(HttpStatusCode.OK, client.runsStatus(pair.token))
    }

    @Test
    fun `a logout body that streams past the ceiling is a 413 after the session has ended`() = testApplication {
        val client = app()
        val pair = client.signIn()

        val response = client.post("/api/v1/logout") {
            header(HttpHeaders.Authorization, "Bearer ${pair.token}")
            setBody(object : OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.Json

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    channel.writeStringUtf8("{\"refreshToken\":\"")
                    channel.writeStringUtf8("x".repeat(MAX_REQUEST_BODY_BYTES.toInt() + 1))
                    channel.writeStringUtf8("\"}")
                }
            })
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(pair.token))
    }

    @Test
    fun `a logout body that streams past the ceiling and is not JSON is a 413 too, after the session has ended`() = testApplication {
        val client = app()
        val pair = client.signIn()

        val response = client.post("/api/v1/logout") {
            header(HttpHeaders.Authorization, "Bearer ${pair.token}")
            setBody(object : OutgoingContent.WriteChannelContent() {
                override val contentType = ContentType.Application.Json

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    channel.writeStringUtf8("x".repeat(MAX_REQUEST_BODY_BYTES.toInt() + 1))
                }
            })
        }

        assertEquals(HttpStatusCode.PayloadTooLarge, response.status)
        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(pair.token))
    }

    @Test
    fun `a body the ceiling cut before the first read of it is a 413 on every route that takes one, and the logout ends the session`() =
        testApplication {
            val auth = TestSignIn()
            val client = app(auth)
            // What RequestBodyLimit leaves when it wins the race with the decoder: a channel closed with its exception, nothing to read.
            application {
                receivePipeline.intercept(ApplicationReceivePipeline.Before) {
                    proceedWith(ByteChannel().apply { cancel(PayloadTooLargeException(MAX_REQUEST_BODY_BYTES)) })
                }
            }
            val pair = auth.sessions.open()

            assertEquals(HttpStatusCode.PayloadTooLarge, client.login().status)
            assertEquals(HttpStatusCode.PayloadTooLarge, client.refresh(pair.refreshToken).status)
            assertEquals(HttpStatusCode.OK, client.runsStatus(pair.token))
            assertEquals(HttpStatusCode.PayloadTooLarge, client.logout(pair.token, "{}").status)
            assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(pair.token))
        }

    // sessions

    @Test
    fun `a sign-in past the cap of live sessions ends the oldest`() = testApplication {
        val auth = TestSignIn(maxSessions = 2)
        val client = app(auth)
        val oldest = client.signIn()
        auth.clock.advanceSeconds(1)
        val middle = client.signIn()
        auth.clock.advanceSeconds(1)
        val newest = client.signIn()

        assertEquals(HttpStatusCode.Unauthorized, client.runsStatus(oldest.token))
        assertEquals(HttpStatusCode.OK, client.runsStatus(middle.token))
        assertEquals(HttpStatusCode.OK, client.runsStatus(newest.token))
        assertEquals(2, auth.sessions.held().sessions)
    }
}
