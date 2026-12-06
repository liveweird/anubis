package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.RepoRef
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CheckRuntimeTest {
    private val context = CheckContext(RepoRef.of("/src/a"))
    private val runtime = CheckRuntime(Duration.ofSeconds(5))

    private fun errorOf(check: FakeCheck): String? = runtime.runAll(context, listOf(check)).single().outcome.error

    private fun throwing(error: Throwable) = FakeCheck("c") { throw error }

    @Test
    fun `results come back in the order of the checks, with what each measured`() {
        val results = runtime.runAll(context, listOf(FakeCheck.measuring("b", "n" to 2.0), FakeCheck.measuring("a", "n" to 1.0)))
        assertEquals(listOf(CheckId("b"), CheckId("a")), results.map { it.check })
        assertEquals(listOf(2.0, 1.0), results.map { it.measurement("n")?.value })
        assertTrue(results.all { it.outcome.error == null && it.durationMs >= 0 })
    }

    @Test
    fun `a check sees the repo it runs against`() {
        val nameLength = FakeCheck("c") { CheckOutcome(listOf(measurement("n", it.repo.name.length.toDouble()))) }
        val seen = runtime.runAll(context, listOf(nameLength))
        assertEquals(1.0, seen.single().measurement("n")?.value)
    }

    @Test
    fun `nothing to run gives nothing back`() {
        assertEquals(emptyList(), runtime.runAll(context, emptyList()))
    }

    @Test
    fun `a check that throws is an error naming the exception and the first line of its message`() {
        assertEquals("failed: IllegalStateException: no token", errorOf(FakeCheck("c") { error("\n  no token  \nsecond line") }))
        assertEquals("failed: java.lang.UnsupportedOperationException", errorOf(throwing(UnsupportedOperationException())))
        assertEquals("failed: java.lang.UnsupportedOperationException", errorOf(throwing(UnsupportedOperationException(" \n "))))
        assertEquals("failed: StackOverflowError: deep", errorOf(throwing(StackOverflowError("deep"))))
    }

    @Test
    fun `a check that reports an error keeps it`() {
        assertEquals("rate limited", errorOf(FakeCheck("c") { CheckOutcome.failed("rate limited") }))
    }

    @Test
    fun `a check that overruns its time-out is interrupted and becomes an error`() {
        val interrupted = CountDownLatch(1)
        val slow = FakeCheck("slow") {
            try {
                Thread.sleep(Duration.ofMinutes(1))
            } catch (e: InterruptedException) {
                interrupted.countDown()
                throw e
            }
            CheckOutcome(emptyList())
        }
        val results = CheckRuntime(Duration.ofMillis(500)).runAll(context, listOf(slow, FakeCheck.measuring("fast", "n" to 1.0)))
        assertEquals("timed out after 500 ms", results[0].outcome.error)
        assertNull(results[1].outcome.error)
        assertTrue(interrupted.await(5, TimeUnit.SECONDS), "the timed-out check was not interrupted")
    }

    @Test
    fun `a check that ignores the interrupt is abandoned, and the run still ends at its time-out`() {
        val release = java.util.concurrent.atomic.AtomicBoolean()
        val stubborn = FakeCheck("stubborn") {
            while (!release.get()) {
                Thread.onSpinWait()
            }
            CheckOutcome(emptyList())
        }
        try {
            val started = System.nanoTime()
            val result = CheckRuntime(Duration.ofMillis(200)).runAll(context, listOf(stubborn)).single()
            assertEquals("timed out after 200 ms", result.outcome.error)
            assertTrue(Duration.ofNanos(System.nanoTime() - started) < Duration.ofSeconds(5), "runAll waited for an abandoned check")
        } finally {
            release.set(true)
        }
    }

    @Test
    fun `no more checks run at once than the parallelism allows, and the time-out counts from each check's start`() {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        val checks = (1..6).map { n ->
            FakeCheck("c$n") {
                peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                Thread.sleep(150)
                running.decrementAndGet()
                CheckOutcome(emptyList())
            }
        }
        // Six checks of 150 ms, two at a time, take ~450 ms in all: past the 400 ms time-out if it counted from submission.
        val results = CheckRuntime(Duration.ofMillis(400), parallelism = 2).runAll(context, checks)
        assertEquals(2, peak.get())
        assertTrue(results.all { it.outcome.error == null }, results.mapNotNull { it.outcome.error }.toString())
    }

    @Test
    fun `the duration is measured on the runtime's clock`() {
        val ticks = AtomicLong()
        val clocked = CheckRuntime(Duration.ofSeconds(5), nanoTime = { ticks.getAndAdd(7_000_000) })
        assertEquals(7, clocked.runAll(context, listOf(FakeCheck.measuring("c", "n" to 1.0))).single().durationMs)
    }

    @Test
    fun `the runtime needs a positive time-out and at least one slot`() {
        listOf(Duration.ZERO, Duration.ofSeconds(-1), Duration.ofNanos(999_999), Duration.ofDays(1).plusNanos(1)).forEach {
            val refusal = assertFailsWith<IllegalArgumentException> { CheckRuntime(it) }
            assertEquals("a check time-out is between 1 ms and 1 day", refusal.message)
        }
        CheckRuntime(Duration.ofMillis(1))
        CheckRuntime(Duration.ofDays(1))
        assertFailsWith<IllegalArgumentException> { CheckRuntime(Duration.ofSeconds(1), parallelism = 0) }
        assertEquals(Duration.ofMinutes(10), CheckRuntime.DEFAULT_TIMEOUT)
    }
}
