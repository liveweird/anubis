package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.KeptDetail
import ch.nokillswit.anubis.store.KeptOverview
import ch.nokillswit.anubis.store.KeptPairTrend
import ch.nokillswit.anubis.store.KeptRun
import ch.nokillswit.anubis.store.KeptRuns
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.RunnerAttempts
import ch.nokillswit.anubis.store.TrendPoint
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HistoryReadsTest {
    /** A history whose reads hold until [PERMITS] of them are in, then stay a moment: a bound that leaks shows as a higher peak. */
    private class SlowHistory(private val waitFor: Int) : History {
        val inFlight = AtomicInteger()
        val peak = AtomicInteger()
        private val arrived = CountDownLatch(waitFor)

        override fun schemaVersion(): Int? = null

        override fun runs(offset: Long, limit: Int): KeptRuns {
            peak.accumulateAndGet(inFlight.incrementAndGet(), ::maxOf)
            arrived.countDown()
            arrived.await(WAIT_SECONDS, TimeUnit.SECONDS)
            Thread.sleep(HOLD_MS)
            inFlight.decrementAndGet()
            return KeptRuns(emptyList(), 0)
        }

        override fun run(id: RunId): KeptRun? = null

        override fun result(id: Long): KeptDetail? = null

        override fun trend(id: Long, limit: Int): List<TrendPoint> = emptyList()

        override fun overview(limit: Int): KeptOverview = KeptOverview(emptyList(), false)

        override fun pairTrend(repo: RepoRef, pack: PackId, offset: Long, limit: Int): KeptPairTrend = KeptPairTrend(emptyList(), 0)

        override fun adoptions(): Map<PackId, List<String>> = emptyMap()

        override fun acceptances(repo: RepoRef, pack: PackId, limit: Int): List<KeptAcceptance> = emptyList()

        override fun runnerAttempts(): RunnerAttempts = RunnerAttempts.NONE
    }

    @Test
    fun `no more reads run at once than the permits, however many ask`() = runBlocking {
        val history = SlowHistory(waitFor = MAX_CONCURRENT_READS)
        val reads = HistoryReads(history)

        withTimeout(TIMEOUT_MS) { (1..4 * MAX_CONCURRENT_READS).map { async { reads.read { runs(0, 1) } } }.awaitAll() }

        assertEquals(MAX_CONCURRENT_READS, history.peak.get())
        assertEquals(0, history.inFlight.get())
    }

    @Test
    fun `the permits are four by default and a read that throws gives its permit back`() = runBlocking {
        assertEquals(4, MAX_CONCURRENT_READS)
        val reads = HistoryReads(FakeHistory().apply { failure = "down" }, permits = 1)

        withTimeout(TIMEOUT_MS) {
            repeat(3) { assertFailsWith<StoreException> { reads.read { schemaVersion() } } }
        }
    }

    @Test
    fun `a read answers what the history answered`() = runBlocking {
        val reads = HistoryReads(FakeHistory(schema = 2))

        assertEquals(2, reads.read { schemaVersion() })
        assertTrue(reads.read { run(RunId("x")) } == null)
    }

    private companion object {
        const val WAIT_SECONDS = 5L
        const val HOLD_MS = 100L
        const val TIMEOUT_MS = 30_000L
    }
}
