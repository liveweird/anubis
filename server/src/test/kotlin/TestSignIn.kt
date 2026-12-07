package ch.nokillswit.anubis.server

import java.security.SecureRandom

const val TEST_EMAIL = "owner@anubis.test"
const val TEST_PASSWORD = "correct horse battery staple"

/** A clock a test moves by hand. */
class TestClock(var now: Long = START) {
    fun advanceSeconds(seconds: Long) {
        now += seconds * 1000
    }

    companion object {
        /** An arbitrary instant: 2027-01-15T08:00:00Z. */
        const val START = 1_800_000_000_000L
    }
}

/** A [SecureRandom] that counts: each call fills its bytes from the running count, so tokens are distinct and none is guessable. */
class CountingRandom : SecureRandom() {
    private var counter = 0

    @Synchronized
    override fun nextBytes(bytes: ByteArray) {
        counter++
        bytes.fill(counter.toByte())
        bytes[0] = (counter / BYTE_VALUES).toByte()
    }

    private companion object {
        const val BYTE_VALUES = 256
    }
}

/** The sign-in of a test app: the test account, a clock the test moves and a counting random. */
class TestSignIn(
    val clock: TestClock = TestClock(),
    maxSessions: Int = MAX_SESSIONS,
    maxTracked: Int = MAX_TRACKED_EMAILS,
    /** Many tests sign in more often than the per-address buckets allow; the bucket tests pass the real limits. */
    perMinute: Int = ROOMY_BUCKETS,
) {
    val sessions = Sessions(clock::now, CountingRandom(), maxSessions)
    val throttle = LoginThrottle(LOCKOUT_THRESHOLD, LOCKOUT_MILLIS, maxTracked, clock::now)
    val signIn = SignIn(Account.of(TEST_EMAIL, TEST_PASSWORD), sessions, throttle, perMinute, perMinute)

    companion object {
        const val ROOMY_BUCKETS = 1_000
    }
}
