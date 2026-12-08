package ch.nokillswit.anubis.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RateLimitLogTest {
    private val clock = TestClock()
    private val log = RateLimitLog(clock = clock::now)

    @Test
    fun `the first rejection of a bucket is written, the rest of the minute are folded into the next line`() {
        assertEquals(0L, log.admit("login"))
        repeat(3) { assertNull(log.admit("login")) }

        clock.advanceSeconds(59)
        assertNull(log.admit("login"))
        clock.advanceSeconds(1)

        assertEquals(4L, log.admit("login"))
        assertNull(log.admit("login"))
    }

    @Test
    fun `every bucket has its own window`() {
        assertEquals(0L, log.admit("login"))
        assertEquals(0L, log.admit("ready"))
        assertNull(log.admit("login"))
        assertNull(log.admit("ready"))
    }

    @Test
    fun `a minute is 60000 milliseconds`() {
        assertEquals(60_000L, RateLimitLog.DEFAULT_INTERVAL_MS)
    }
}
