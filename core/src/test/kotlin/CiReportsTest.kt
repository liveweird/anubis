package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CiReportsTest {
    private val address = "https://github.com/liveweird/hammurabi"
    private val recent = "recent $address $REPORTS_ARTIFACT"
    private val kover = """<report><counter type="LINE" missed="10" covered="90"/></report>"""
    private val summary = """{"total":{"lines":{"total":10,"covered":5}}}"""
    private val notZip = "the artifact is not a readable zip"
    private val badKover = "the Kover report in the artifact is not a valid JaCoCo-format report"
    private val badSummary = "the coverage summary in the artifact is not a valid vitest coverage-summary.json"

    private fun artifact(id: Long, vararg files: Pair<String, String>) =
        CiArtifact(FakeArtifacts.run(Instant.parse("2026-12-12T00:00:00Z"), id), FakeArtifacts.zip(linkedMapOf(*files)))

    private fun full(id: Long) = artifact(id, "kover/report.xml" to kover, "coverage-summary.json" to summary)

    @Test
    fun `two readers of one repo download each artifact once and get the same instances`() {
        val artifacts = FakeArtifacts(full(9), listOf(full(8)))
        val reports = CiReports(artifacts)
        val first = reports.recent(address).toList()
        val second = reports.recent(address).toList()
        assertEquals(listOf(9L, 8L), first.map { it.run.id })
        assertEquals(first.size, second.size)
        first.indices.forEach { assertSame(first[it], second[it]) }
        assertEquals(listOf(recent, "download run 9", "download run 8"), artifacts.asked)
    }

    @Test
    fun `a reader that takes one downloads one, and a later reader that takes all downloads only the rest`() {
        val artifacts = FakeArtifacts(full(9), listOf(full(8), full(7)))
        val reports = CiReports(artifacts)
        val newest = reports.recent(address).first()
        assertEquals(listOf(recent, "download run 9"), artifacts.asked)
        val all = reports.recent(address).toList()
        assertSame(newest, all.first())
        assertEquals(listOf(recent, "download run 9", "download run 8", "download run 7"), artifacts.asked)
    }

    @Test
    fun `at most three artifacts are looked at`() {
        val artifacts = FakeArtifacts(full(9), listOf(full(8), full(7), full(6)))
        val reports = CiReports(artifacts)
        assertEquals(3, reports.recent(address).toList().size)
        assertEquals(3, reports.recent(address).toList().size)
        assertEquals(listOf(recent, "download run 9", "download run 8", "download run 7"), artifacts.asked)
    }

    @Test
    fun `two addresses have two looks, and no artifact is an empty sequence asked once`() {
        val artifacts = FakeArtifacts(full(9))
        val reports = CiReports(artifacts)
        val other = "https://github.com/liveweird/toadie"
        assertEquals(1, reports.recent(address).count())
        assertEquals(1, reports.recent(other).count())
        assertEquals(listOf(recent, "download run 9", "recent $other $REPORTS_ARTIFACT", "download run 9"), artifacts.asked)
        val none = FakeArtifacts()
        val empty = CiReports(none)
        assertEquals(0, empty.recent(address).count())
        assertEquals(0, empty.recent(address).count())
        assertEquals(listOf(recent), none.asked)
    }

    @Test
    fun `a failure of the CI is thrown to every reader that gets that far, the same exception, and the CI is not asked again`() {
        val failing = FakeArtifacts(failure = "GitHub answered 503 for /x")
        val reports = CiReports(failing)
        val one = assertFailsWith<CiArtifactsException> { reports.recent(address).toList() }
        val two = assertFailsWith<CiArtifactsException> { reports.recent(address).toList() }
        assertSame(one, two)
        assertEquals("GitHub answered 503 for /x", one.message)
        assertEquals(listOf(recent), failing.asked)

        val downloads = AtomicInteger()
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String) = sequence {
                downloads.incrementAndGet()
                yield(full(9))
                throw CiArtifactsException("GitHub answered 502 for /x")
            }
        }
        val cut = CiReports(wire)
        val seen = mutableListOf<Long>()
        val first = assertFailsWith<CiArtifactsException> { cut.recent(address).forEach { seen += it.run.id } }
        val later = assertFailsWith<CiArtifactsException> { cut.recent(address).forEach { seen += it.run.id } }
        assertSame(first, later)
        assertEquals("GitHub answered 502 for /x", first.message)
        assertEquals(listOf(9L, 9L), seen, "the artifact read before the failure is handed to both readers")
        assertEquals(1, downloads.get())
    }

    @Test
    fun `bytes that are no zip fail that position for every reader, after one download`() {
        val artifacts = FakeArtifacts(CiArtifact(FakeArtifacts.run(Instant.EPOCH), "nope".toByteArray()), listOf(full(8)))
        val reports = CiReports(artifacts)
        assertEquals(notZip, assertFailsWith<CiArtifactsException> { reports.recent(address).first() }.message)
        assertEquals(notZip, assertFailsWith<CiArtifactsException> { reports.recent(address).first() }.message)
        assertEquals(listOf(recent, "download run 7"), artifacts.asked)
    }

    @Test
    fun `a part that is not valid throws only when asked, with the same text each time, and a part the artifact lacks is null`() {
        val reports = CiReports(
            FakeArtifacts(
                artifact(9, "kover/report.xml" to "<report>", "coverage-summary.json" to summary),
                listOf(artifact(8, "kover/report.xml" to kover, "coverage-summary.json" to "{}"), artifact(7, "x.txt" to "")),
            ),
        )
        val (badKoverOnly, badSummaryOnly, bare) = reports.recent(address).toList()
        repeat(2) {
            assertEquals(badKover, assertFailsWith<CiArtifactsException> { badKoverOnly.kover() }.message)
            assertEquals(5.0 / 10 * 100, badKoverOnly.coverageSummary()?.lines?.pct)
            assertEquals(90.0, badSummaryOnly.kover()?.lines?.pct)
            assertEquals(badSummary, assertFailsWith<CiArtifactsException> { badSummaryOnly.coverageSummary() }.message)
        }
        assertNull(bare.kover())
        assertNull(bare.coverageSummary())
        assertNull(bare.testTimes())
    }

    @Test
    fun `a bad TEST-xml fails only the times, a good one beside a bad report is read, and two directories are one total`() {
        val good = """<testsuite name="a.A" time="1"><testcase name="t" time="1"/></testsuite>"""
        val other = """<testsuite name="b.B" time="2"><testcase name="u" time="0.5"/><testcase name="v" time="1.5"/></testsuite>"""
        val reports = CiReports(
            FakeArtifacts(
                artifact(9, "kover/report.xml" to kover, "test-results/test/TEST-a.A.xml" to "<testsuite/>"),
                listOf(
                    artifact(8, "kover/report.xml" to "<report>", "test-results/test/TEST-a.A.xml" to good),
                    artifact(7, "test-results/test/TEST-a.A.xml" to good, "test-results/planTest/TEST-b.B.xml" to other),
                ),
            ),
        )
        val (badTimes, badReport, two) = reports.recent(address).toList()
        repeat(2) {
            assertEquals(JUnitReport.PROBLEM, assertFailsWith<CiArtifactsException> { badTimes.testTimes() }.message)
            assertEquals(90.0, badTimes.kover()?.lines?.pct)
            assertEquals(badKover, assertFailsWith<CiArtifactsException> { badReport.kover() }.message)
            assertEquals(1, badReport.testTimes()?.tests)
        }
        val times = checkNotNull(two.testTimes())
        assertEquals(3, times.tests)
        assertEquals(3_000, times.classMillis)
        assertSame(times, two.testTimes())
    }

    @Test
    fun `a refused part is kept without a cause, whatever the reader met, and is the same exception each time`() {
        val odd = "<!DOCTYPE testsuite [\u0001]><testsuite name=\"s\" time=\"1\"/>"
        val reports = CiReports(
            FakeArtifacts(
                artifact(
                    9,
                    "kover/report.xml" to "<report>",
                    "coverage-summary.json" to "{ not json",
                    "test-results/test/TEST-a.A.xml" to "<testsuite",
                ),
                listOf(artifact(8, "kover/report.xml" to "<!DOCTYPE report [\u0001]><report/>", "TEST-b.B.xml" to odd)),
            ),
        )
        val (bad, odder) = reports.recent(address).toList()
        listOf<Pair<String, () -> Any?>>(
            badKover to bad::kover, badSummary to bad::coverageSummary, JUnitReport.PROBLEM to bad::testTimes,
            badKover to odder::kover, JUnitReport.PROBLEM to odder::testTimes,
        ).forEach { (message, part) ->
            val first = assertFailsWith<CiArtifactsException> { part() }
            assertEquals(message, first.message)
            assertNull(first.cause, "what is kept for the run holds no parser's exception")
            assertSame(first, assertFailsWith<CiArtifactsException> { part() })
        }
    }

    @Test
    fun `a step cut short by anything but the CI is not repeated, and the next reader is told so`() {
        val cuts = AtomicInteger()
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String) = sequence {
                yield(full(9))
                cuts.incrementAndGet()
                error("interrupted in the download")
            }
        }
        val reports = CiReports(wire)
        val seen = mutableListOf<Long>()
        val read = { reports.recent(address).forEach { seen += it.run.id } }
        assertEquals("interrupted in the download", assertFailsWith<IllegalStateException> { read() }.message)
        assertEquals(CiReports.CUT_SHORT, assertFailsWith<CiArtifactsException> { read() }.message)
        assertEquals(listOf(9L, 9L), seen, "the artifact read before the cut is still handed to both")
        assertEquals(1, cuts.get())
    }

    @Test
    fun `a failure of recent itself is kept like a failed download`() {
        val asks = AtomicInteger()
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String): Sequence<CiArtifact> {
                asks.incrementAndGet()
                throw CiArtifactsException("GitHub refused")
            }
        }
        val reports = CiReports(wire)
        assertEquals("GitHub refused", assertFailsWith<CiArtifactsException> { reports.recent(address).toList() }.message)
        assertEquals("GitHub refused", assertFailsWith<CiArtifactsException> { reports.recent(address).toList() }.message)
        assertEquals(1, asks.get())
    }

    /** Waits, without sleeping, until a thread is queued on [lock] (the second reader waiting for the first one's step). */
    private fun awaitWaiter(lock: ReentrantLock) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS)
        while (!lock.hasQueuedThreads() && System.nanoTime() < deadline) Thread.yield()
        assertTrue(lock.hasQueuedThreads(), "the second reader never waited")
    }

    @Test
    fun `two threads reading at once wait for one download and get the same artifact`() {
        val gate = CountDownLatch(1)
        val downloads = AtomicInteger()
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String) = sequence {
                downloads.incrementAndGet()
                gate.await(WAIT_SECONDS, TimeUnit.SECONDS)
                yield(full(9))
            }
        }
        val lock = ReentrantLock()
        val reports = CiReports(wire) { lock }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val answers = List(2) {
                pool.submit<Any> {
                    ready.countDown()
                    go.await(WAIT_SECONDS, TimeUnit.SECONDS)
                    reports.recent(address).first()
                }
            }
            assertTrue(ready.await(WAIT_SECONDS, TimeUnit.SECONDS))
            go.countDown()
            // One is in the download, held by the gate; the other is queued on the first one's step.
            awaitWaiter(lock)
            gate.countDown()
            val (one, two) = answers.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
            assertNotNull(one)
            assertSame(one, two)
            assertEquals(1, downloads.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a waiter that is interrupted leaves without a step, and the next reader still downloads and is not told it was cut short`() {
        val gate = CountDownLatch(1)
        val inDownload = CountDownLatch(1)
        val starts = AtomicInteger()
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String) = sequence {
                starts.incrementAndGet()
                inDownload.countDown()
                gate.await(WAIT_SECONDS, TimeUnit.SECONDS)
                yield(full(9))
                // As a real download, which an interrupted thread cannot make: it throws at once, and a step that began would be cut.
                if (Thread.interrupted()) throw InterruptedException()
                yield(full(8))
            }
        }
        val lock = ReentrantLock()
        val reports = CiReports(wire) { lock }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val holder = pool.submit<Any> { reports.recent(address).first() }
            assertTrue(inDownload.await(WAIT_SECONDS, TimeUnit.SECONDS))
            val waiterThread = AtomicReference<Thread>()
            val waiter = pool.submit<Any> {
                waiterThread.set(Thread.currentThread())
                reports.recent(address).toList()
            }
            awaitWaiter(lock)
            // The abandoned check: its thread is interrupted while it waits for the monitor of a download it will not use.
            waiterThread.get().interrupt()
            val left = assertFailsWith<ExecutionException> { waiter.get(WAIT_SECONDS, TimeUnit.SECONDS) }
            assertTrue(left.cause is InterruptedException, "the waiter left with an interruption: ${left.cause}")
            gate.countDown()
            holder.get(WAIT_SECONDS, TimeUnit.SECONDS)
            val next = reports.recent(address).toList()
            assertEquals(listOf(9L, 8L), next.map { it.run.id })
            assertEquals(1, starts.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a thread interrupted before it asks, or as it wins the lock, leaves without touching the look, the flag kept`() {
        val artifacts = FakeArtifacts(full(9))
        val interrupting = AtomicBoolean(false)
        val lock = object : ReentrantLock() {
            override fun lockInterruptibly() {
                super.lockInterruptibly()
                // An interrupt that comes as the lock is handed over: the lock is won with the flag set.
                if (interrupting.get()) Thread.currentThread().interrupt()
            }
        }
        val reports = CiReports(artifacts) { lock }
        Thread.currentThread().interrupt()
        assertFailsWith<InterruptedException> { reports.recent(address).first() }
        assertEquals(emptyList(), artifacts.asked)
        interrupting.set(true)
        assertFailsWith<InterruptedException> { reports.recent(address).first() }
        assertTrue(Thread.interrupted(), "the flag is still set for whoever called")
        assertFalse(lock.isLocked, "the lock is released")
        assertEquals(emptyList(), artifacts.asked)
        // Nothing was touched: the next reader reads, with a request, and is not told "cut short".
        interrupting.set(false)
        assertEquals(9, reports.recent(address).first().run.id)
        assertEquals(listOf(recent, "download run 9"), artifacts.asked)
    }

    @Test
    fun `the CI and what it serves are the CI's own`() {
        val reports = CiReports(FakeArtifacts(serving = false, ci = "github-actions"))
        assertEquals("github-actions", reports.ci)
        assertEquals(false, reports.serves(address))
        assertEquals(true, CiReports(FakeArtifacts()).serves(address))
    }

    private companion object {
        const val WAIT_SECONDS = 10L
    }
}
