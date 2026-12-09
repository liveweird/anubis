package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.RunKind
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The report app's read of the baseline acceptances (V3), on a throwaway Postgres: `History.acceptances` and a ratchet's `acceptance`. */
class PostgresAcceptancesHistoryTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)
    private val history = PostgresHistory.connect(url, PostgresTestSupport.PASSWORD, user = PostgresTestSupport.USER)

    private val widgets = RepoRef.of("https://github.com/acme/widgets")
    private val gadgets = RepoRef.of("https://github.com/acme/gadgets")
    private val conv = PackId("conv.v1")
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"), atMost("suppressions", "unjustified", 0.0))
    private val t0 = Instant.parse("2026-12-07T10:00:00Z")

    private fun key(repo: RepoRef) = BaselineKey(repo.address, conv, MeasurementRef(CheckId("suppressions"), "count"))

    private fun result(repo: RepoRef, count: Double, baselines: Baselines): PackResult {
        val measured = CheckOutcome(
            listOf(measurement("count", count, Direction.LOWER_IS_BETTER), measurement("unjustified", 0.0)),
            provenance = Provenance("suppressions-scan", "1.2"),
        )
        return Evaluator.evaluate(repo, ratcheted, listOf(CheckResult(CheckId("suppressions"), measured, 12)), baselines = baselines)
    }

    private fun run(id: String, startedHoursAfter: Long, vararg results: PackResult): Run {
        val started = t0.plus(Duration.ofHours(startedHoursAfter))
        return Run(RunId(id), "0.16.0", started, started.plusMillis(9_250), results.toList())
    }

    private val count = MeasurementRef(CheckId("suppressions"), "count")
    private val firstAcceptedAt = t0.plusSeconds(100_000)

    private fun accept(repo: RepoRef, value: Double, reason: String, at: Instant, pack: PackId = conv) =
        store.accept(BaselineAcceptance(repo.address, pack, count, value, reason), at)

    /** Keeps run [id] of [repo] measuring [value] against a baseline of [baseline] (none: the pair has none yet). */
    private fun keepAgainst(id: String, hours: Long, repo: RepoRef, value: Double, baseline: Double?) {
        val baselines = if (baseline == null) Baselines.Known(emptyMap()) else Baselines.Known(mapOf(key(repo) to baseline))
        store.record(run(id, hours, result(repo, value, baselines)), RunKind.DUE)
    }

    private fun resultOf(runId: String): Long = assertNotNull(history.run(RunId(runId))).results.single().id

    @Test
    fun `a pair's acceptances come newest first, bounded, and only its own`() {
        keepAgainst("run-1", 0, widgets, 5.0, null)
        keepAgainst("run-2", 1, widgets, 8.0, 5.0)
        accept(widgets, 8.0, "a new, explained suppression", firstAcceptedAt)
        keepAgainst("run-3", 2, widgets, 12.0, 8.0)
        accept(widgets, 12.0, "again\nwith a <b>second</b> line", firstAcceptedAt.plusSeconds(60))
        keepAgainst("run-4", 3, gadgets, 3.0, null)
        keepAgainst("run-5", 4, gadgets, 4.0, 3.0)
        accept(gadgets, 4.0, "someone else's", firstAcceptedAt.plusSeconds(120))

        val all = history.acceptances(widgets, conv, 50)

        assertEquals(listOf(12.0, 8.0), all.map { it.newValue })
        assertEquals(
            KeptAcceptance(
                id = all[1].id,
                check = CheckId("suppressions"),
                measurement = "count",
                oldValue = 5.0,
                newValue = 8.0,
                reason = "a new, explained suppression",
                acceptedAt = firstAcceptedAt,
                resultId = resultOf("run-2"),
            ),
            all[1],
        )
        assertEquals(8.0, all[0].oldValue)
        assertEquals("again\nwith a <b>second</b> line", all[0].reason)
        assertEquals(listOf(12.0), history.acceptances(widgets, conv, 1).map { it.newValue })
        assertEquals(listOf(4.0), history.acceptances(gadgets, conv, 50).map { it.newValue })
        assertEquals(emptyList(), history.acceptances(widgets, PackId("other.v1"), 50))
        assertFailsWith<IllegalArgumentException> { history.acceptances(widgets, conv, 0) }
    }

    @Test
    fun `an acceptance with no baseline before has no old value`() {
        store.record(run("run-1", 0, result(widgets, 5.0, Baselines.Unreadable("the store was down"))), RunKind.DUE)
        accept(widgets, 5.0, "first", firstAcceptedAt)

        assertNull(history.acceptances(widgets, conv, 5).single().oldValue)
    }

    @Test
    fun `a ratchet carries the acceptance that set the baseline it was judged against, until a run moves the baseline`() {
        keepAgainst("run-1", 0, widgets, 5.0, null)
        keepAgainst("run-2", 1, widgets, 8.0, 5.0)
        accept(widgets, 8.0, "a justified one", firstAcceptedAt)
        keepAgainst("run-3", 2, widgets, 9.0, 8.0)
        keepAgainst("run-4", 3, widgets, 7.0, 8.0)
        keepAgainst("run-5", 4, widgets, 7.0, 7.0)

        fun acceptanceOf(runId: String) =
            assertNotNull(history.result(resultOf(runId))).thresholds.first { it.kind == Bound.Kind.RATCHET }.acceptance

        assertNull(acceptanceOf("run-1"))
        // The result the acceptance was made from was judged against the baseline before it.
        assertNull(acceptanceOf("run-2"))
        val shown = assertNotNull(acceptanceOf("run-3"))
        assertEquals(
            listOf(5.0, 8.0, "a justified one", firstAcceptedAt),
            listOf(shown.oldValue, shown.newValue, shown.reason, shown.acceptedAt),
        )
        assertEquals(shown, acceptanceOf("run-4"))
        // run-4 improved the baseline to 7: the baseline run-5 is judged against is a run's, not the acceptance's.
        assertNull(acceptanceOf("run-5"))
        assertNull(assertNotNull(history.result(resultOf("run-3"))).thresholds.first { it.kind == Bound.Kind.AT_MOST }.acceptance)
    }

    @Test
    fun `an acceptance the store wrote is on the ratchet of the next run, which judged itself by the baselines the store read`() {
        fun keepAsTheCliDoes(id: String, hours: Long, value: Double) {
            val baselines = Baselines.Known(store.baselines(setOf(key(widgets))))
            store.record(run(id, hours, result(widgets, value, baselines)), RunKind.DUE)
        }
        keepAsTheCliDoes("run-1", 0, 5.0)
        keepAsTheCliDoes("run-2", 1, 8.0)
        assertTrue(accept(widgets, 8.0, "a justified one", firstAcceptedAt) is AcceptanceOutcome.Accepted)

        keepAsTheCliDoes("run-3", 2, 9.0)

        val ratchet = assertNotNull(history.result(resultOf("run-3"))).thresholds.first { it.kind == Bound.Kind.RATCHET }
        assertEquals(8.0, ratchet.limit)
        val shown = assertNotNull(ratchet.acceptance)
        assertEquals(
            listOf(5.0, 8.0, "a justified one", firstAcceptedAt),
            listOf(shown.oldValue, shown.newValue, shown.reason, shown.acceptedAt),
        )
        assertEquals(listOf(shown), history.acceptances(widgets, conv, 5))
    }

    @Test
    fun `the newest acceptance of a measurement is the one a ratchet carries`() {
        keepAgainst("run-1", 0, widgets, 5.0, null)
        keepAgainst("run-2", 1, widgets, 8.0, 5.0)
        accept(widgets, 8.0, "first", firstAcceptedAt)
        keepAgainst("run-3", 2, widgets, 12.0, 8.0)
        accept(widgets, 12.0, "second", firstAcceptedAt.plusSeconds(60))
        keepAgainst("run-4", 3, widgets, 12.0, 12.0)

        val ratchet = assertNotNull(history.result(resultOf("run-4"))).thresholds.first { it.kind == Bound.Kind.RATCHET }

        assertEquals("second", ratchet.acceptance?.reason)
    }
}
