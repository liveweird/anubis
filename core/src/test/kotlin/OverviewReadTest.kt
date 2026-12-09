package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.RunKind
import java.time.Duration
import java.time.Instant
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The overview's read (a loose index scan for the newest result of each pair, the last scores in one statement) against the
 * statements it replaced, which are written out here as the oracle, over a randomised history: pairs with gaps (a pair is absent from
 * most runs), results without a score, several runs of both kinds, and runs that are gone.
 */
class OverviewReadTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)
    private val history = PostgresHistory.connect(url, PostgresTestSupport.PASSWORD, user = PostgresTestSupport.USER)

    // Names with a hyphen, an underscore and a digit, whose order a locale collation would change (the test image's is byte order):
    // the loose scan is held to the index's order, whatever the collation.
    private val repos = listOf("a", "a-b", "a_b", "ab", "b", "z9").map { RepoRef.of("https://github.com/acme/$it") }
    private val packs = listOf(
        pack("conv.v1", ratchet("suppressions", "count"), atMost("suppressions", "unjustified", 0.0)),
        pack("other.v1", atMost("suppressions", "count", 9.0)),
        pack("conv.v2", atMost("suppressions", "count", 4.0)),
    )

    private fun result(repo: RepoRef, pack: Pack, random: Random): PackResult =
        if (random.nextInt(4) == 0) {
            Evaluator.evaluate(repo, pack, emptyList(), notApplicable = mapOf(CheckId("suppressions") to "no Kotlin"))
        } else {
            val outcome = CheckOutcome(
                listOf(measurement("count", random.nextInt(14).toDouble()), measurement("unjustified", random.nextInt(2).toDouble())),
                provenance = Provenance("suppressions-scan", "1.2"),
            )
            Evaluator.evaluate(repo, pack, listOf(CheckResult(CheckId("suppressions"), outcome, 12)))
        }

    private fun <T> query(sql: String, read: (java.sql.ResultSet) -> T): List<T> = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(read(rows)) } }
        }
    }

    private data class Row(val id: Long, val runId: String, val repo: String, val pack: String, val score: Int?)

    private fun rows(sql: String) =
        query(sql) { Row(it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getObject(5) as Int?) }

    @Test
    fun `the overview equals what its two old statements read, on a history with gaps, results without a score and runs that are gone`() {
        val random = Random(20261209)
        val t0 = Instant.parse("2026-12-07T10:00:00Z")
        val keptPrevious = mutableMapOf<String, Map<Pair<String, PackId>, Int>>()
        repeat(40) { n ->
            val kept = repos.flatMap { repo -> packs.map { repo to it } }.filter { random.nextInt(10) < 4 }
            if (kept.isEmpty()) return@repeat
            val started = t0.plus(Duration.ofHours(n.toLong()))
            val results = kept.map { (repo, pack) -> result(repo, pack, random) }
            val run = Run(RunId("run-$n"), "0.30.0", started, started.plusMillis(9_000), results)
            keptPrevious[run.id.value] = store.record(run, if (n % 3 == 0) RunKind.SWEEP else RunKind.DUE).previous
        }
        // Three runs are gone, as a prune that committed between the read's statements leaves them (the foreign keys are dropped).
        PostgresTestSupport.connect(database).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute("ALTER TABLE results DROP CONSTRAINT results_run_id_fkey")
                statement.execute("ALTER TABLE baselines DROP CONSTRAINT baselines_run_id_fkey")
                keptPrevious.keys.shuffled(random).take(3).forEach { statement.execute("DELETE FROM runs WHERE run_id = '$it'") }
            }
        }
        val all = rows("SELECT id, run_id, repo, pack, score FROM results")
        val live = query("SELECT run_id FROM runs") { it.getString(1) }.toSet()
        assertTrue(all.map { it.repo to it.pack }.toSet().size >= 12, "the history holds most pairs")
        assertTrue(all.count { it.score == null } >= 5, "and results without a score")
        assertTrue(all.any { it.runId !in live }, "and results whose run is gone")

        for (limit in listOf(1, 2, 5, 11, 17, 18, 19, 100)) {
            // The old read: DISTINCT ON over the index, one id more than asked; the first `limit` rows; one probe of the last score each.
            val distinct = "SELECT DISTINCT ON (repo, pack) id FROM results ORDER BY repo, pack, id DESC LIMIT ${limit + 1}"
            val newest = query(distinct) { it.getLong(1) }
            val expected = newest.take(limit).map { id -> all.single { it.id == id } }.filter { it.runId in live }.map { row ->
                val before = all.filter { it.repo == row.repo && it.pack == row.pack && it.score != null && it.id < row.id }
                listOf(row.id, row.runId, row.repo, row.pack, row.score, before.maxByOrNull { it.id }?.score)
            }
            val overview = history.overview(limit)
            val actual = overview.items.map {
                with(it.result) { listOf(id, it.runId.value, repo, pack.value, score, previousScore) }
            }
            assertEquals(expected, actual, "limit $limit")
            assertEquals(newest.size > limit, overview.truncated, "limit $limit")
        }

        // Without any database ordering: the newest result of a pair is its greatest id (and its run is not gone).
        val everyPair = history.overview(100).items
        val greatest = all.groupBy { it.repo to it.pack }.mapValues { (_, results) -> results.maxOf { it.id } }
        assertEquals(
            greatest.values.filter { id -> all.single { it.id == id }.runId in live }.toSet(),
            everyPair.map { it.result.id }.toSet(),
        )

        // The rule of the 6.9 message's delta: what a run was told at its keep is what its page shows, for every result of every run left.
        for (runId in live) {
            val page = checkNotNull(history.run(RunId(runId))).results
            assertEquals(
                page.map { keptPrevious.getValue(runId)[it.repo to it.pack] },
                page.map { it.previousScore },
                runId,
            )
        }
    }
}
