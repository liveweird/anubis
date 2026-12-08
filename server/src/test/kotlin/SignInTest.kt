package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SignInTest {
    private val config = testConfig()

    @Test
    fun `the real sign-in is the configured account on the system clock, with the documented limits`() {
        val before = System.currentTimeMillis()

        val signIn = SignIn.of(config)

        assertEquals(10, signIn.loginPerMinute)
        assertEquals(30, signIn.refreshPerMinute)
        assertEquals(Credentials.VALID, signIn.account.check(" ME@anubis.test", TEST_APP_PASSWORD))
        assertEquals(Credentials.UNKNOWN_EMAIL, signIn.account.check("owner@anubis.test", TEST_APP_PASSWORD))
        val pair = signIn.sessions.open()
        assertNotNull(signIn.sessions.authenticate(pair.token))
        assertEquals(900, (pair.expiresAt - before) / 1000)
        assertNull(signIn.throttle.preflight("me@anubis.test"))
    }

    @Test
    fun `the documented constants are the ones asked for`() {
        assertEquals(900L, ACCESS_SECONDS)
        assertEquals(3600L, REFRESH_SECONDS)
        assertEquals(60_000L, REPLAY_GRACE_MILLIS)
        assertEquals(5, LOCKOUT_THRESHOLD)
        assertEquals(15L * 60 * 1000, LOCKOUT_MILLIS)
    }
}
