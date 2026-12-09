package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Pruned
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.StoreException
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Retention of old runs (0.29.0, `anubis store prune`): the store's side, on a throwaway Postgres. What it removes (a run with
 * everything that hangs off it), what it never removes (the run of a pair's newest result and of the newest earlier scored one, the
 * run a baseline or an acceptance refers to), that a dry run writes nothing and that a failure undoes the whole delete.
 */
class PruneStoreTest {
    private val database = PostgresTestSupport.newDatabase()
    private val store = PostgresStore.connect(PostgresTestSupport.storeUrl(database), PostgresTestSupport.PASSWORD)

    private val widgets = RepoRef.of("https://github.com/acme/widgets")
    private val gadgets = RepoRef.of("https://github.com/acme/gadgets")
    private val plain = pack("plain.v1", atMost("suppressions", "unjustified", 0.0))
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"))
    private val count = MeasurementRef(CheckId("suppressions"), "count")
    private val now = Instant.parse("2026-12-09T12:00:00Z")
    private val cutoff = now.minus(Duration.ofDays(40))

    private fun daysAgo(days: Long): Instant = now.minus(Duration.ofDays(days))

    /** A pass of [pack] for [repo] with two findings and the measurement [value] of `count`; no score when [applies] is false. */
    private fun result(repo: RepoRef, pack: Pack, value: Double = 0.0, applies: Boolean = true): PackResult {
        if (!applies) return Evaluator.evaluate(repo, pack, emptyList(), notApplicable = mapOf(CheckId("suppressions") to "no Kotlin"))
        val findings = listOf(Finding("a.kt", 1, Severity.LOW, "one"), Finding("b.kt", null, Severity.HIGH, "two"))
        val measured = listOf(measurement("count", value, Direction.LOWER_IS_BETTER), measurement("unjustified", 0.0))
        val outcome = CheckOutcome(measured, findings)
        val checks = listOf(CheckResult(CheckId("suppressions"), outcome, 5))
        return Evaluator.evaluate(repo, pack, checks, baselines = Baselines.Known(emptyMap()))
    }

    private fun keep(id: String, startedAt: Instant, vararg results: PackResult) {
        store.record(Run(RunId(id), "0.28.0", startedAt, startedAt.plusSeconds(9), results.toList()), RunKind.DUE)
    }

    private fun query(sql: String): List<List<String?>> = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                val columns = rows.metaData.columnCount
                buildList { while (rows.next()) add((1..columns).map { rows.getString(it) }) }
            }
        }
    }

    private fun execute(sql: String) {
        PostgresTestSupport.connect(database).use { connection -> connection.createStatement().use { it.execute(sql) } }
    }

    private fun runIds(): List<String> = query("SELECT run_id FROM runs ORDER BY started_at, run_id").map { it.single()!! }

    private val tables = listOf("runs", "results", "measurements", "baselines", "checks", "thresholds", "findings", "baseline_acceptances")

    private fun rowCounts(): Map<String, String?> = tables.associateWith { query("SELECT count(*) FROM $it").single().single() }

    private fun prune(delete: Boolean, before: Instant = cutoff): Pruned = store.retention.pruneRuns(before, delete)

    @Test
    fun `a dry run says what would go and writes nothing, and a delete removes exactly that with everything that hangs off the runs`() {
        // Four old runs, two new ones: the newest result's run and the one before it are the pair's, so the four old ones go.
        listOf("o1", "o2", "o3", "o4").forEachIndexed { i, id -> keep(id, daysAgo(90L - i), result(widgets, plain)) }
        keep("n1", daysAgo(2), result(widgets, plain))
        keep("n2", daysAgo(1), result(widgets, plain))
        val before = rowCounts()

        val dry = prune(delete = false)
        assertEquals(Pruned(4, 4, 8, daysAgo(90), daysAgo(87), spared = 0, deleted = false), dry)
        assertEquals(before, rowCounts(), "a dry run deletes nothing")

        val done = prune(delete = true)
        assertEquals(dry.copy(deleted = true), done)
        assertEquals(listOf("n1", "n2"), runIds())
        assertEquals(
            mapOf(
                "runs" to "2", "results" to "2", "measurements" to "4", "baselines" to "0", "checks" to "2", "thresholds" to "2",
                "findings" to "4", "baseline_acceptances" to "0",
            ),
            rowCounts(),
        )
        assertEquals(listOf(listOf("n1"), listOf("n2")), query("SELECT run_id FROM results ORDER BY id"))

        // Nothing is left to prune: a second delete says so.
        assertEquals(Pruned(0, 0, 0, null, null, spared = 0, deleted = true), prune(delete = true))
    }

    @Test
    fun `an empty store has nothing to prune, a dry run included`() {
        assertEquals(Pruned(0, 0, 0, null, null, spared = 0, deleted = false), prune(delete = false))
        assertEquals(Pruned(0, 0, 0, null, null, spared = 0, deleted = true), prune(delete = true))
    }

    @Test
    fun `a run that started exactly at the cut-off is kept, one a millisecond before it goes`() {
        keep("edge", cutoff, result(widgets, plain))
        keep("older", cutoff.minusMillis(1), result(widgets, plain))
        keep("n1", daysAgo(2), result(widgets, plain))
        keep("n2", daysAgo(1), result(widgets, plain))
        assertEquals(Pruned(1, 1, 2, cutoff.minusMillis(1), cutoff.minusMillis(1), spared = 0, deleted = true), prune(delete = true))
        assertEquals(listOf("edge", "n1", "n2"), runIds())
    }

    @Test
    fun `the run of a pair's newest result is kept even when it is old, so the overview never changes`() {
        // gadgets' only kept result is in an old run: the overview shows it, so its run stays. widgets' old runs go.
        keep("g", daysAgo(90), result(gadgets, plain))
        listOf("w1", "w2", "w3").forEachIndexed { i, id -> keep(id, daysAgo(80L - i), result(widgets, plain)) }
        keep("n1", daysAgo(2), result(widgets, plain))
        keep("n2", daysAgo(1), result(widgets, plain))

        assertEquals(Pruned(3, 3, 6, daysAgo(80), daysAgo(78), spared = 1, deleted = true), prune(delete = true))
        assertEquals(listOf("g", "n1", "n2"), runIds())
    }

    @Test
    fun `the run of the newest earlier result that has a score is kept too, for the overview's change since last`() {
        keep("o1", daysAgo(90), result(widgets, plain))
        keep("o2", daysAgo(89), result(widgets, plain))
        keep("o3", daysAgo(88), result(widgets, plain))
        // The newest result has no score (NOT_APPLICABLE), so the one before it, o3, is what "since last" reads.
        keep("o4", daysAgo(87), result(widgets, plain, applies = false))

        assertEquals(Pruned(2, 2, 4, daysAgo(90), daysAgo(89), spared = 2, deleted = true), prune(delete = true))
        assertEquals(listOf("o3", "o4"), runIds())
    }

    @Test
    fun `a pair whose only kept result is not applicable has no earlier score to keep a run for`() {
        keep("o1", daysAgo(90), result(widgets, plain, applies = false))
        assertEquals(Pruned(0, 0, 0, null, null, spared = 1, deleted = true), prune(delete = true))
        assertEquals(listOf("o1"), runIds())
    }

    @Test
    fun `the run that set a baseline is kept, and the baseline still points at it`() {
        keep("r1", daysAgo(90), result(widgets, ratcheted, value = 5.0))
        keep("r2", daysAgo(89), result(widgets, ratcheted, value = 9.0))
        keep("r3", daysAgo(88), result(widgets, ratcheted, value = 9.0))
        keep("n1", daysAgo(2), result(widgets, ratcheted, value = 9.0))
        keep("n2", daysAgo(1), result(widgets, ratcheted, value = 9.0))
        assertEquals(listOf(listOf("5", "r1")), query("SELECT value, run_id FROM baselines WHERE measurement = 'count'"))

        assertEquals(Pruned(2, 2, 4, daysAgo(89), daysAgo(88), spared = 1, deleted = true), prune(delete = true))
        assertEquals(listOf("r1", "n1", "n2"), runIds())
        assertEquals(listOf(listOf("5", "r1")), query("SELECT value, run_id FROM baselines WHERE measurement = 'count'"))
    }

    @Test
    fun `the run of a result an acceptance names is kept even after a better run moved the baseline on`() {
        keep("r1", daysAgo(90), result(widgets, ratcheted, value = 5.0))
        keep("r2", daysAgo(89), result(widgets, ratcheted, value = 9.0))
        val accepted = store.accept(BaselineAcceptance(widgets.address, PackId("conv.v1"), count, 9.0, "new suppression"), daysAgo(88))
        assertTrue(accepted is AcceptanceOutcome.Accepted, accepted.toString())
        // A later improvement moves the baseline off r2; the acceptance row still names r2's result.
        keep("r3", daysAgo(70), result(widgets, ratcheted, value = 3.0))
        keep("n1", daysAgo(2), result(widgets, ratcheted, value = 3.0))
        keep("n2", daysAgo(1), result(widgets, ratcheted, value = 3.0))
        assertEquals(listOf(listOf("3", "r3")), query("SELECT value, run_id FROM baselines"))

        // r1 is the only old run nothing refers to: r2 (the acceptance), r3 (the baseline) stay.
        assertEquals(Pruned(1, 1, 2, daysAgo(90), daysAgo(90), spared = 2, deleted = true), prune(delete = true))
        assertEquals(listOf("r2", "r3", "n1", "n2"), runIds())
        assertEquals(listOf(listOf("1")), query("SELECT count(*) FROM baseline_acceptances"))
    }

    @Test
    fun `the attempts and the known pairs are never touched, and an attempt may name a run that is gone`() {
        listOf("o1", "o2").forEachIndexed { i, id -> keep(id, daysAgo(90L - i), result(widgets, plain)) }
        keep("n1", daysAgo(2), result(widgets, plain))
        keep("n2", daysAgo(1), result(widgets, plain))
        store.recordAttempt(RunAttempt(RunKind.DUE, daysAgo(60), daysAgo(60).plusSeconds(5), 0, 1, "o1", null))
        store.rememberPairs(listOf(KnownPair(PairKey("ADR-0042", PackId("plain.v1"), 7), widgets.address)), daysAgo(100))
        val pairs = query("SELECT * FROM known_pairs")

        assertEquals(2, prune(delete = true).runs)
        assertEquals(listOf(listOf("o1")), query("SELECT run_id FROM run_attempts"))
        assertEquals(pairs, query("SELECT * FROM known_pairs"))
    }

    @Test
    fun `a failure in the middle of the delete undoes all of it`() {
        listOf("o1", "o2").forEachIndexed { i, id -> keep(id, daysAgo(90L - i), result(widgets, plain)) }
        keep("n1", daysAgo(2), result(widgets, plain))
        keep("n2", daysAgo(1), result(widgets, plain))
        val before = rowCounts()
        // The findings, checks, thresholds, measurements and results go first; the runs' own delete fails last.
        execute(
            """
            CREATE FUNCTION refuse_runs_delete() RETURNS trigger LANGUAGE plpgsql
                AS ${'$'}${'$'} BEGIN RAISE EXCEPTION 'no deletes'; END ${'$'}${'$'};
            CREATE TRIGGER no_runs_delete BEFORE DELETE ON runs FOR EACH ROW EXECUTE FUNCTION refuse_runs_delete();
            """.trimIndent(),
        )

        val failure = assertFailsWith<StoreException> { prune(delete = true) }
        assertTrue("no deletes" in failure.message!!, failure.message)
        assertEquals(before, rowCounts(), "nothing was deleted: one transaction")

        execute("DROP TRIGGER no_runs_delete ON runs")
        assertEquals(2, prune(delete = true).runs)
        assertEquals(listOf("n1", "n2"), runIds())
        assertNull(prune(delete = false).oldest)
    }
}
