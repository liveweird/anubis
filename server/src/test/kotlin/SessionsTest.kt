package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SessionsTest {
    private val clock = TestClock()
    private val sessions = Sessions(clock::now, CountingRandom())

    private fun issued(result: Refreshed): TokenPair = assertIs<Refreshed.Issued>(result).pair

    @Test
    fun `a token is 32 random bytes as 43 base64url characters, and a pair carries the documented lifetimes`() {
        val pair = sessions.open()

        for (token in listOf(pair.token, pair.refreshToken)) {
            assertEquals(43, token.length)
            assertTrue(token.all { it.isLetterOrDigit() || it == '-' || it == '_' }, token)
        }
        assertNotEquals(pair.token, pair.refreshToken)
        assertEquals(clock.now + 900_000, pair.expiresAt)
        assertEquals(clock.now + 3_600_000, pair.refreshExpiresAt)
    }

    @Test
    fun `the access token authenticates its session until the instant it expires`() {
        val pair = sessions.open()

        assertNotNull(sessions.authenticate(pair.token))
        assertNull(sessions.authenticate(pair.refreshToken), "a refresh token is no access token")
        assertNull(sessions.authenticate("not-a-token"))
        clock.now = pair.expiresAt - 1
        assertNotNull(sessions.authenticate(pair.token))
        clock.now = pair.expiresAt
        assertNull(sessions.authenticate(pair.token))
    }

    @Test
    fun `refreshing retires the presented token, replaces the pair and gives the new one a full lifetime`() {
        val first = sessions.open()
        clock.advanceSeconds(600)

        val second = issued(sessions.refresh(first.refreshToken))

        assertNull(sessions.authenticate(first.token), "the superseded access token stops working")
        assertNotNull(sessions.authenticate(second.token))
        assertEquals(clock.now + 900_000, second.expiresAt)
        assertEquals(clock.now + 3_600_000, second.refreshExpiresAt)
        assertEquals(1, sessions.held().sessions)
    }

    @Test
    fun `a session that keeps refreshing outlives one refresh token`() {
        var pair = sessions.open()
        repeat(5) {
            clock.advanceSeconds(1_800)
            pair = issued(sessions.refresh(pair.refreshToken))
        }

        assertNotNull(sessions.authenticate(pair.token))
    }

    @Test
    fun `a retired token presented inside its grace gets another pair, twice, and the pair it replaced stays refreshable`() {
        val first = sessions.open()
        val second = issued(sessions.refresh(first.refreshToken))
        clock.now += 59_999

        val third = assertIs<Refreshed.Issued>(sessions.refresh(first.refreshToken))
        val fourth = assertIs<Refreshed.Issued>(sessions.refresh(first.refreshToken))

        assertTrue(third.graceReplay && fourth.graceReplay)
        assertNull(sessions.authenticate(second.token))
        assertNull(sessions.authenticate(third.pair.token), "the newest pair supersedes the one before")
        assertNotNull(sessions.authenticate(fourth.pair.token))
        // The pair a replay replaced was itself retired then, so it too may come back inside ITS grace.
        assertIs<Refreshed.Issued>(sessions.refresh(third.pair.refreshToken))
        assertIs<Refreshed.Issued>(sessions.refresh(second.refreshToken))
    }

    @Test
    fun `a retired token presented a third time inside its grace ends the session`() {
        val first = sessions.open()
        val second = issued(sessions.refresh(first.refreshToken))
        sessions.refresh(first.refreshToken)
        sessions.refresh(first.refreshToken)

        assertEquals(Refreshed.Refused(RefreshRefusal.REPLAYED), sessions.refresh(first.refreshToken))
        assertEquals(0, sessions.held().sessions)
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(second.refreshToken))
    }

    @Test
    fun `a retired token presented after its grace ends the whole session, every token of it`() {
        val first = sessions.open()
        val second = issued(sessions.refresh(first.refreshToken))
        clock.now += 59_999
        val current = issued(sessions.refresh(second.refreshToken))
        clock.now += 1

        assertEquals(Refreshed.Refused(RefreshRefusal.REPLAYED), sessions.refresh(first.refreshToken))

        assertNull(sessions.authenticate(current.token))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(current.refreshToken))
        assertEquals(0, sessions.held().sessions)
        assertEquals(0, sessions.held().retired, "nothing of the session is remembered")
    }

    @Test
    fun `a replay of one session leaves the others alone`() {
        val mine = sessions.open()
        val other = sessions.open()
        sessions.refresh(mine.refreshToken)
        clock.advanceSeconds(61)

        assertEquals(Refreshed.Refused(RefreshRefusal.REPLAYED), sessions.refresh(mine.refreshToken))

        assertNotNull(sessions.authenticate(other.token))
        assertEquals(1, sessions.held().sessions)
    }

    @Test
    fun `an unknown refresh token is refused without ending anything`() {
        val pair = sessions.open()

        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh("not-a-token"))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(pair.token), "an access token is no refresh token")
        assertNotNull(sessions.authenticate(pair.token))
    }

    @Test
    fun `an expired refresh token is unknown and its session is gone`() {
        val pair = sessions.open()
        clock.now = pair.refreshExpiresAt

        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(pair.refreshToken))
        assertEquals(0, sessions.held().sessions)
    }

    @Test
    fun `a retired token is forgotten when it would have expired`() {
        val first = sessions.open()
        clock.advanceSeconds(1_800)
        issued(sessions.refresh(first.refreshToken))
        assertEquals(1, sessions.held().retired)

        clock.now = first.refreshExpiresAt
        sessions.open()

        assertEquals(2, sessions.held().sessions, "the session is alive: only the retired token ran out")
        assertEquals(0, sessions.held().retired)
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(first.refreshToken))
    }

    @Test
    fun `a sign-in past the cap drops the session that was issued longest ago`() {
        val capped = Sessions(clock::now, CountingRandom(), maxSessions = 2)
        val oldest = capped.open()
        clock.advanceSeconds(1)
        val middle = capped.open()
        clock.advanceSeconds(1)
        val refreshed = issued(capped.refresh(oldest.refreshToken))
        clock.advanceSeconds(1)

        val newest = capped.open()

        assertEquals(2, capped.held().sessions)
        assertNull(capped.authenticate(middle.token), "the middle one was issued longest ago: refreshing renewed the oldest")
        assertNotNull(capped.authenticate(refreshed.token))
        assertNotNull(capped.authenticate(newest.token))
    }

    @Test
    fun `a revoked session loses every token it had, a gone one is no error`() {
        val pair = sessions.open()
        val id = assertNotNull(sessions.authenticate(pair.token))
        val second = issued(sessions.refresh(pair.refreshToken))

        sessions.revoke(id)
        sessions.revoke(id)
        sessions.revoke(Long.MAX_VALUE)

        assertNull(sessions.authenticate(second.token))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(second.refreshToken))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(pair.refreshToken))
        assertEquals(0, sessions.held().retired)
    }

    @Test
    fun `revoking by a refresh token ends the session it is, or was, the token of`() {
        val one = sessions.open()
        val oneNow = issued(sessions.refresh(one.refreshToken))
        val two = sessions.open()
        val three = sessions.open()

        sessions.revokeByRefresh(one.refreshToken)
        sessions.revokeByRefresh(two.refreshToken)
        sessions.revokeByRefresh("not-a-token")

        assertNull(sessions.authenticate(oneNow.token), "a retired token names its session too")
        assertNull(sessions.authenticate(two.token))
        assertNotNull(sessions.authenticate(three.token))
        assertEquals(1, sessions.held().sessions)
    }

    @Test
    fun `a session ends 12 hours after its sign-in, however often it refreshes, and no pair outlives that`() {
        val end = clock.now + MAX_SESSION_SECONDS * 1000
        var pair = sessions.open()
        assertEquals(12 * 3600L, MAX_SESSION_SECONDS)

        while (pair.refreshExpiresAt < end) {
            clock.advanceSeconds(2_400)
            pair = issued(sessions.refresh(pair.refreshToken))
            assertTrue(pair.expiresAt <= end && pair.refreshExpiresAt <= end, "no pair outlives the session")
        }
        assertEquals(end, pair.refreshExpiresAt, "the last refresh token ends with the session, not an hour after its issue")
        clock.now = end - 600_000
        pair = issued(sessions.refresh(pair.refreshToken))
        assertEquals(end, pair.expiresAt, "the access token is cut to the end of the session too")
        assertNotNull(sessions.authenticate(pair.token))

        clock.now = end
        assertNull(sessions.authenticate(pair.token))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(pair.refreshToken))
        assertEquals(0, sessions.held().sessions)
        assertEquals(0, sessions.held().retired)
    }

    @Test
    fun `a session past its 12 hours takes no refresh token, retired or current`() {
        val first = sessions.open()
        val second = issued(sessions.refresh(first.refreshToken))
        clock.advanceSeconds(MAX_SESSION_SECONDS)

        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(first.refreshToken))
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), sessions.refresh(second.refreshToken))
    }

    @Test
    fun `at most the cap of retired refresh tokens are remembered, the oldest forgotten first`() {
        val capped = Sessions(clock::now, CountingRandom(), maxRetired = 3)
        val first = capped.open()
        var pair = first
        val retiredTokens = mutableListOf(first.refreshToken)
        repeat(4) {
            pair = issued(capped.refresh(pair.refreshToken))
            retiredTokens += pair.refreshToken
        }
        retiredTokens.removeLast()

        assertEquals(3, capped.held().retired)
        assertEquals(Refreshed.Refused(RefreshRefusal.UNKNOWN), capped.refresh(retiredTokens[0]), "the oldest was forgotten, not replayed")
        assertIs<Refreshed.Issued>(capped.refresh(retiredTokens[3]), "the newest retired one is still inside its grace")
        assertEquals(10_000, MAX_RETIRED)
    }
}
