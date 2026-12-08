package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.KEEP_LOCK_KEY
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreTimeouts
import ch.nokillswit.anubis.store.StoredBaseline
import org.flywaydb.core.Flyway
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Re-accepting a ratchet baseline (V3, DESIGN.md Q15): the store's side of `anubis baseline`, on a throwaway Postgres. */
class BaselineAcceptanceTest {
    private val database = PostgresTestSupport.newDatabase()
    private val store = PostgresStore.connect(PostgresTestSupport.storeUrl(database), PostgresTestSupport.PASSWORD)

    private val widgets = RepoRef.of("https://github.com/acme/widgets")
    private val gadgets = RepoRef.of("https://github.com/acme/gadgets")
    private val conv = PackId("conv.v1")
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"))
    private val other = pack("other.v1", ratchet("suppressions", "count"))
    private val count = MeasurementRef(CheckId("suppressions"), "count")
    private val finished = Instant.parse("2026-12-07T10:00:09Z")
    private val acceptedAt = Instant.parse("2026-12-08T12:00:00.500Z")
    private var runs = 0

    private fun kept(result: PackResult, id: String) {
        store.record(Run(RunId(id), "0.21.0", finished.minusSeconds(9), finished.plusSeconds(runs.toLong()), listOf(result)), RunKind.DUE)
    }

    private fun measured(repo: RepoRef, value: Double, direction: Direction, pack: Pack, baselines: Baselines): PackResult {
        val outcome = CheckOutcome(listOf(measurement("count", value, direction)))
        return Evaluator.evaluate(repo, pack, listOf(CheckResult(CheckId("suppressions"), outcome, 5)), baselines = baselines)
    }

    /** Keeps a run of conv.v1 for [repo] that measured [value], judged against [baselines]. */
    private fun keep(
        repo: RepoRef,
        value: Double,
        direction: Direction = Direction.LOWER_IS_BETTER,
        baselines: Baselines = Baselines.Known(emptyMap()),
        id: String = "run-${++runs}",
    ) = kept(measured(repo, value, direction, ratcheted, baselines), id)

    /** Keeps a run of another pack, whose results are not conv.v1's. */
    private fun keepOther(repo: RepoRef, value: Double, id: String = "run-${++runs}") =
        kept(measured(repo, value, Direction.LOWER_IS_BETTER, other, Baselines.NONE), id)

    /** Keeps a run in which the check did not apply: a kept result with no measurement. */
    private fun keepNotApplicable(repo: RepoRef, id: String = "run-${++runs}") =
        kept(Evaluator.evaluate(repo, ratcheted, emptyList(), notApplicable = mapOf(CheckId("suppressions") to "no Kotlin")), id)

    private fun known(repo: RepoRef, value: Double, pack: PackId = conv) =
        Baselines.Known(mapOf(BaselineKey(repo.address, pack, count) to value))

    /** What the user asks for: the baseline of [ref] to become [value], the newest kept value they reviewed. */
    private fun acceptance(
        value: Double,
        repo: RepoRef = widgets,
        reason: String = "a justified one",
        pack: PackId = conv,
        ref: MeasurementRef = count,
    ) = BaselineAcceptance(repo.address, pack, ref, value, reason)

    private fun query(sql: String): List<List<String?>> = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                val columns = rows.metaData.columnCount
                buildList { while (rows.next()) add((1..columns).map { rows.getString(it) }) }
            }
        }
    }

    private fun resultId(runId: String): Long = query("SELECT id FROM results WHERE run_id = '$runId'").single().single()!!.toLong()

    @Test
    fun `an acceptance sets the baseline to the newest kept value, writes it down, and says what it replaced`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        assertEquals(listOf(listOf("5")), query("SELECT value FROM baselines"))

        val outcome = store.accept(acceptance(8.0, reason = "a new, explained suppression"), acceptedAt)

        assertEquals(AcceptanceOutcome.Accepted(5.0, 8.0, resultId("run-2"), "run-2"), outcome)
        assertEquals(
            listOf(listOf("8", "LOWER_IS_BETTER", "run-2", acceptedAt.toEpochMilli().toString())),
            query("SELECT value, direction, run_id, set_at FROM baselines"),
        )
        assertEquals(
            listOf(
                listOf(
                    widgets.address, "conv.v1", "suppressions", "count", "5", "8", "a new, explained suppression",
                    acceptedAt.toEpochMilli().toString(), resultId("run-2").toString(),
                ),
            ),
            query(
                "SELECT repo, pack, check_id, measurement, old_value, new_value, reason, accepted_at, result_id " +
                    "FROM baseline_acceptances",
            ),
        )
        // The next run is judged against the accepted value.
        assertEquals(
            listOf(StoredBaseline(widgets.address, conv, count, 8.0, acceptedAt, "run-2", "a new, explained suppression")),
            store.storedBaselines(null, null),
        )
        val key = BaselineKey(widgets.address, conv, count)
        assertEquals(mapOf(key to 8.0), store.baselines(setOf(key)))
    }

    @Test
    fun `a higher-is-better measurement regresses downwards, and a later better run takes the baseline back from the acceptance`() {
        keep(widgets, 10.0, Direction.HIGHER_IS_BETTER)
        keep(widgets, 6.0, Direction.HIGHER_IS_BETTER, baselines = known(widgets, 10.0))
        assertEquals(AcceptanceOutcome.Accepted(10.0, 6.0, resultId("run-2"), "run-2"), store.accept(acceptance(6.0), acceptedAt))
        assertEquals("a justified one", store.storedBaselines(null, null).single().acceptedBecause)

        // A run that does better moves it, as ever: the rule is unchanged, and the baseline is no longer the acceptance's.
        keep(widgets, 9.0, Direction.HIGHER_IS_BETTER, baselines = known(widgets, 6.0))
        val advanced = store.storedBaselines(null, null).single()
        assertEquals(9.0, advanced.value)
        assertEquals("run-3", advanced.runId)
        assertNull(advanced.acceptedBecause)
        assertEquals(1, query("SELECT count(*) FROM baseline_acceptances").single().single()!!.toInt())
    }

    @Test
    fun `a higher-is-better value that is not below its baseline is nothing to accept`() {
        keep(widgets, 10.0, Direction.HIGHER_IS_BETTER)
        keep(widgets, 10.0, Direction.HIGHER_IS_BETTER, baselines = known(widgets, 10.0))
        val why = "nothing to accept: the baseline already holds the newest value 10"
        assertEquals(AcceptanceOutcome.Refused(why), store.accept(acceptance(10.0), acceptedAt))
        PostgresTestSupport.connect(database).use { it.createStatement().use { s -> s.execute("UPDATE baselines SET value = 4") } }
        assertEquals(
            AcceptanceOutcome.Refused("nothing to accept: the newest value 10 is not worse than the baseline 4"),
            store.accept(acceptance(10.0), acceptedAt),
        )
        assertEquals(emptyList(), query("SELECT id FROM baseline_acceptances"))
    }

    @Test
    fun `a baseline that was edited by hand after an acceptance is no longer the acceptance's`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        store.accept(acceptance(8.0), acceptedAt)
        PostgresTestSupport.connect(database).use { it.createStatement().use { s -> s.execute("UPDATE baselines SET value = 7") } }
        assertNull(store.storedBaselines(null, null).single().acceptedBecause)
    }

    @Test
    fun `a pair with no baseline yet is accepted as a first one, with no old value`() {
        keep(widgets, 4.0, baselines = Baselines.Unreadable("the store was down"))
        assertEquals(emptyList(), query("SELECT value FROM baselines"))

        assertEquals(AcceptanceOutcome.Accepted(null, 4.0, resultId("run-1"), "run-1"), store.accept(acceptance(4.0), acceptedAt))
        assertEquals(listOf(listOf("4", "run-1")), query("SELECT value, run_id FROM baselines"))
        assertEquals(listOf(listOf(null, "4")), query("SELECT old_value, new_value FROM baseline_acceptances"))
    }

    @Test
    fun `nothing is accepted when there is no kept result, no such measurement in the newest, or the baseline already holds the value`() {
        fun refused(request: BaselineAcceptance = acceptance(5.0)) = (store.accept(request, acceptedAt) as AcceptanceOutcome.Refused).why

        assertEquals("no result of conv.v1 for ${widgets.address} has been kept", refused())

        keep(widgets, 5.0)
        keepOther(gadgets, 5.0)
        // Another pack's or another repo's results are not this pair's.
        assertEquals("no result of other.v1 for ${widgets.address} has been kept", refused(acceptance(5.0, pack = PackId("other.v1"))))
        assertEquals("no result of conv.v1 for ${gadgets.address} has been kept", refused(acceptance(5.0, gadgets)))

        val missing = MeasurementRef(CheckId("suppressions"), "unjustified")
        assertEquals(
            "the newest kept result of conv.v1 for ${widgets.address} (result ${resultId("run-1")}, run run-1) " +
                "has no measurement suppressions.unjustified",
            refused(acceptance(5.0, ref = missing)),
        )
        // The newest result is the one that counts: here the check did not apply, so the measurement is absent from it.
        keepNotApplicable(widgets)
        assertEquals(
            "the newest kept result of conv.v1 for ${widgets.address} (result ${resultId("run-3")}, run run-3) " +
                "has no measurement suppressions.count",
            refused(),
        )

        keep(widgets, 5.0, baselines = known(widgets, 5.0))
        assertEquals("nothing to accept: the baseline already holds the newest value 5", refused())

        // A value better than the baseline (a baseline loosened by hand) is not a regression either.
        PostgresTestSupport.connect(database).use { it.createStatement().use { s -> s.execute("UPDATE baselines SET value = 9") } }
        assertEquals("nothing to accept: the newest value 5 is not worse than the baseline 9", refused())

        assertEquals(listOf(listOf("9")), query("SELECT value FROM baselines WHERE repo = '${widgets.address}'"))
        assertEquals(emptyList(), query("SELECT id FROM baseline_acceptances"))
    }

    @Test
    fun `the baseline and its acceptance are written in one transaction`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        // PostgreSQL refuses a NUL in text: the acceptance's row fails after the baseline was written, and the baseline goes back.
        assertFailsWith<StoreException> { store.accept(acceptance(8.0, reason = "no\u0000way"), acceptedAt) }
        assertEquals(listOf(listOf("5", "run-1")), query("SELECT value, run_id FROM baselines"))
        assertEquals(emptyList(), query("SELECT id FROM baseline_acceptances"))
        // ...and the same request, with a reason Postgres can keep, goes through.
        assertEquals(8.0, (store.accept(acceptance(8.0), acceptedAt) as AcceptanceOutcome.Accepted).newValue)
    }

    @Test
    fun `an acceptance waits for a keep in progress, taking the keep lock first`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        val strict = PostgresStore.connect(
            PostgresTestSupport.storeUrl(database),
            PostgresTestSupport.PASSWORD,
            StoreTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(1), Duration.ofSeconds(60)),
        )
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)") }
            val error = assertFailsWith<StoreException> { strict.accept(acceptance(8.0), acceptedAt) }
            assertTrue("statement timeout" in error.message.orEmpty(), error.message)
            locker.rollback()
        }
        assertEquals(emptyList(), query("SELECT id FROM baseline_acceptances"))
        assertEquals(5.0, store.storedBaselines(null, null).single().value)
    }

    @Test
    fun `only the value the user reviewed is accepted, a newer kept value is refused, and nothing is written`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        // The user reviewed 8; a run kept 12 since (or the user asked for 7 by mistake): neither is the newest value.
        keep(widgets, 12.0, baselines = known(widgets, 5.0))
        val refusal = "the newest kept value of suppressions.count is 12 (result ${resultId("run-3")}, run run-3), " +
            "not 8: review it and accept that value"
        assertEquals(AcceptanceOutcome.Refused(refusal), store.accept(acceptance(8.0), acceptedAt))
        assertEquals(
            AcceptanceOutcome.Refused(refusal.replace("not 8", "not 7.5")),
            store.accept(acceptance(7.5), acceptedAt),
        )
        assertEquals(listOf(listOf("5", "run-1")), query("SELECT value, run_id FROM baselines"))
        assertEquals(emptyList(), query("SELECT id FROM baseline_acceptances"))
        // The value in front of the user is accepted as ever.
        assertEquals(AcceptanceOutcome.Accepted(5.0, 12.0, resultId("run-3"), "run-3"), store.accept(acceptance(12.0), acceptedAt))
    }

    @Test
    fun `an acceptance that waited for a keep reads what that keep committed, not what was there before`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        val waiting = Executors.newSingleThreadExecutor()
        try {
            PostgresTestSupport.connect(database).use { locker ->
                locker.autoCommit = false
                locker.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)") }
                // The acceptance of 12 would be refused against what is committed now (8): it can only succeed by reading after the lock.
                val pending = waiting.submit<AcceptanceOutcome> { store.accept(acceptance(12.0), acceptedAt) }
                awaitBlockedOnKeepLock()
                assertEquals(false, pending.isDone)
                locker.createStatement().use { statement ->
                    statement.execute("INSERT INTO runs VALUES ('run-3', 'DUE', '0.21.0', 1, 2)")
                    statement.execute(
                        "INSERT INTO results (run_id, repo, pack, verdict, score) " +
                            "VALUES ('run-3', '${widgets.address}', 'conv.v1', 'PASS', 100)",
                    )
                    statement.execute(
                        "INSERT INTO measurements (result_id, check_id, name, value, unit, direction) " +
                            "SELECT id, 'suppressions', 'count', 12, 'count', 'LOWER_IS_BETTER' FROM results WHERE run_id = 'run-3'",
                    )
                }
                locker.commit()
                assertEquals(AcceptanceOutcome.Accepted(5.0, 12.0, resultId("run-3"), "run-3"), pending.get(30, TimeUnit.SECONDS))
            }
        } finally {
            waiting.shutdownNow()
        }
        assertEquals(12.0, store.storedBaselines(null, null).single().value)
    }

    /** Waits until a session waits for the keep lock (an advisory lock not granted), so the acceptance is really blocked. */
    private fun awaitBlockedOnKeepLock() {
        repeat(WAIT_ATTEMPTS) {
            if (query("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted").single().single() != "0") return
            Thread.sleep(WAIT_STEP_MS)
        }
        error("no session waited for the keep lock")
    }

    @Test
    fun `the baselines list is in key order and narrows by repo and by pack`() {
        assertEquals(emptyList(), store.storedBaselines(null, null))
        keep(widgets, 5.0, id = "run-w")
        keep(gadgets, 7.0, id = "run-g")
        keepOther(widgets, 2.0, id = "run-o")

        fun listed(repo: RepoRef?, pack: PackId?) =
            store.storedBaselines(repo?.address, pack).map { Triple(it.repo, it.pack.value, it.value) }
        assertEquals(
            listOf(
                Triple(gadgets.address, "conv.v1", 7.0),
                Triple(widgets.address, "conv.v1", 5.0),
                Triple(widgets.address, "other.v1", 2.0),
            ),
            listed(null, null),
        )
        assertEquals(listOf(Triple(widgets.address, "conv.v1", 5.0), Triple(widgets.address, "other.v1", 2.0)), listed(widgets, null))
        assertEquals(listOf(Triple(gadgets.address, "conv.v1", 7.0), Triple(widgets.address, "conv.v1", 5.0)), listed(null, conv))
        assertEquals(listOf(Triple(widgets.address, "other.v1", 2.0)), listed(widgets, PackId("other.v1")))
        assertEquals(emptyList(), listed(gadgets, PackId("other.v1")))

        val run = store.storedBaselines(gadgets.address, conv).single()
        assertEquals("run-g", run.runId)
        assertNull(run.acceptedBecause)
        assertEquals(count, run.measurement)
        assertEquals(finished, run.setAt, "a run sets a baseline at the time it finished")
    }

    @Test
    fun `the newest of two acceptances of one baseline is the reason that is listed`() {
        keep(widgets, 5.0)
        keep(widgets, 8.0, baselines = known(widgets, 5.0))
        store.accept(acceptance(8.0, reason = "first"), acceptedAt.minusSeconds(60))
        keep(widgets, 12.0, baselines = known(widgets, 8.0))
        store.accept(acceptance(12.0, reason = "second"), acceptedAt)
        assertEquals("second", store.storedBaselines(null, null).single().acceptedBecause)
        assertEquals(listOf("first", "second"), query("SELECT reason FROM baseline_acceptances ORDER BY id").map { it.single() })
        assertEquals(
            listOf(listOf("5", "8"), listOf("8", "12")),
            query("SELECT old_value, new_value FROM baseline_acceptances ORDER BY id"),
        )
    }

    @Test
    fun `a reason must say something and fit 500 characters`() {
        listOf("", "   ", "\n\t").forEach { assertFailsWith<IllegalArgumentException> { acceptance(5.0, reason = it) } }
        assertEquals(500, acceptance(5.0, reason = "x".repeat(500)).reason.length)
        assertFailsWith<IllegalArgumentException> { acceptance(5.0, reason = "x".repeat(501)) }
    }

    @Test
    fun `a 0 point 20 CLI, which knows V1 and V2 only, keeps working on a store already at V3`() {
        keep(widgets, 5.0)
        val older = Files.createTempDirectory("anubis-v2-only")
        try {
            val migrations = File(System.getProperty("repo.root")).resolve("core/src/main/resources/db/migration")
            listOf("V1__create_store.sql", "V2__keep_detail.sql").forEach { Files.copy(migrations.resolve(it).toPath(), older.resolve(it)) }
            val flyway = Flyway.configure()
                .dataSource(PostgresTestSupport.jdbcUrl(database), PostgresTestSupport.USER, PostgresTestSupport.PASSWORD)
                .locations("filesystem:$older")
                .ignoreMigrationPatterns("*:future")
                .cleanDisabled(true)
                .load()
            assertEquals(0, flyway.migrate().migrationsExecuted)
            flyway.validate()
        } finally {
            older.toFile().deleteRecursively()
        }
    }

    private companion object {
        const val WAIT_ATTEMPTS = 200
        const val WAIT_STEP_MS = 50L
    }
}
