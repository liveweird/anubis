package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class LoginThrottleTest {
    private val clock = TestClock(START)

    private fun throttle(threshold: Int = 3, maxTracked: Int = 100) = LoginThrottle(threshold, LOCK, maxTracked, clock::now)

    @Test
    fun `the threshold-th consecutive failure locks the email, and the lock lifts when its window ends`() {
        val throttle = throttle()

        assertEquals(Failure.Recorded, throttle.recordFailure("a@test"))
        assertEquals(Failure.Recorded, throttle.recordFailure("a@test"))
        assertEquals(Failure.LockedNow(LOCK / 1000), throttle.recordFailure("a@test"))
        assertEquals(Refusal(Refused.LOCKED, LOCK / 1000), throttle.preflight("a@test"))

        clock.now += LOCK - 1
        assertEquals(Refusal(Refused.LOCKED, 1), throttle.preflight("a@test"), "a millisecond left rounds up to a second")
        clock.now += 1
        assertNull(throttle.preflight("a@test"))
    }

    @Test
    fun `a failure counts for the lock window after the last one, not after the first`() {
        val throttle = throttle()

        throttle.recordFailure("a@test")
        clock.now += LOCK - 1
        throttle.recordFailure("a@test")
        clock.now += LOCK - 1
        assertEquals(Failure.LockedNow(LOCK / 1000), throttle.recordFailure("a@test"), "the window slides with each failure")

        val other = throttle()
        other.recordFailure("b@test")
        clock.now += LOCK
        assertEquals(Failure.Recorded, other.recordFailure("b@test"), "a failure older than the window is forgotten")
    }

    @Test
    fun `a failure while locked is refused and does not extend the lock`() {
        val throttle = throttle(threshold = 1)
        throttle.recordFailure("a@test")
        clock.now += 10_000

        val refused = assertIs<Failure.Refused>(throttle.recordFailure("a@test"))

        assertEquals(Refusal(Refused.LOCKED, LOCK / 1000 - 10), refused.refusal)
    }

    @Test
    fun `a success clears the counter, and a lock that tripped since the preflight refuses it`() {
        val throttle = throttle()
        throttle.recordFailure("a@test")
        throttle.recordFailure("a@test")

        assertNull(throttle.recordSuccess("a@test"))
        assertEquals(Failure.Recorded, throttle.recordFailure("a@test"), "the counter started over")

        val locked = throttle(threshold = 1)
        locked.recordFailure("b@test")
        assertEquals(Refusal(Refused.LOCKED, LOCK / 1000), locked.recordSuccess("b@test"))
    }

    @Test
    fun `case and padding of the email do not tell two submissions apart, and an unknown email is throttled like any`() {
        val throttle = throttle(threshold = 2)

        throttle.recordFailure("Ghost@Nowhere")
        assertEquals(Failure.LockedNow(LOCK / 1000), throttle.recordFailure("  ghost@nowhere "))
        assertEquals(Refusal(Refused.LOCKED, LOCK / 1000), throttle.preflight("GHOST@NOWHERE"))
    }

    @Test
    fun `a full throttle refuses a new email but lets a tracked one carry on, and expired state frees a slot`() {
        val throttle = throttle(maxTracked = 2)
        throttle.recordFailure("a@test")
        throttle.recordFailure("b@test")

        assertEquals(Refusal(Refused.FULL, LOCK / 1000), throttle.preflight("c@test"))
        assertEquals(Failure.Refused(Refusal(Refused.FULL, LOCK / 1000)), throttle.recordFailure("c@test"))
        assertNull(throttle.preflight("a@test"))
        assertEquals(Failure.Recorded, throttle.recordFailure("a@test"))

        clock.now += LOCK
        assertNull(throttle.preflight("c@test"))
        assertEquals(Failure.Recorded, throttle.recordFailure("c@test"))
    }

    @Test
    fun `a success at a full throttle for an email it does not track is refused like the preflight`() {
        val throttle = throttle(maxTracked = 1)
        throttle.recordFailure("a@test")

        assertEquals(Refusal(Refused.FULL, LOCK / 1000), throttle.recordSuccess("c@test"))
    }

    private companion object {
        const val START = 1_800_000_000_000L
        const val LOCK = 900_000L
    }
}
