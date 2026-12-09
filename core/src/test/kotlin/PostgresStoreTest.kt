package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.store.KEEP_LOCK_KEY
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreTimeouts
import ch.nokillswit.anubis.store.StoreUrl
import org.flywaydb.core.Flyway
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PostgresStoreTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)

    private val repo = RepoRef.of("https://github.com/acme/widgets")
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"), atMost("suppressions", "unjustified", 0.0))
    private val started = Instant.parse("2026-12-07T10:00:00Z")
    private val finished = Instant.parse("2026-12-07T10:00:09.250Z")
    private var runs = 0

    private fun key(repo: RepoRef = this.repo, name: String = "count") =
        BaselineKey(repo.address, PackId("conv.v1"), MeasurementRef(CheckId("suppressions"), name))

    /** The pack's result for a repo whose suppressions check measured [count], judged against [baselines]. */
    private fun result(
        count: Double,
        direction: Direction = Direction.LOWER_IS_BETTER,
        baselines: Baselines = Baselines.NONE,
        repo: RepoRef = this.repo,
        provenance: Provenance? = Provenance("suppressions-scan", "1.2"),
    ): PackResult {
        val measured = CheckOutcome(
            listOf(measurement("count", count, direction), measurement("unjustified", 0.0)),
            provenance = provenance,
        )
        return Evaluator.evaluate(repo, ratcheted, listOf(CheckResult(CheckId("suppressions"), measured, 12)), baselines = baselines)
    }

    private fun run(vararg results: PackResult, id: String = "run-${++runs}") =
        Run(RunId(id), "0.15.0", started, finished, results.toList())

    private fun query(sql: String): List<List<String?>> = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement ->
            statement.executeQuery(sql).use { rows ->
                val columns = rows.metaData.columnCount
                buildList { while (rows.next()) add((1..columns).map { rows.getString(it) }) }
            }
        }
    }

    private val keptTables = listOf("runs", "results", "measurements", "baselines", "checks", "thresholds", "findings")

    private fun baselineOf(name: String = "count"): List<List<String?>> =
        query("SELECT value, run_id FROM baselines WHERE measurement = '$name'")

    @Test
    fun `the first call migrates a fresh database, and a second store finds it migrated`() {
        assertEquals(emptyMap(), store.baselines(setOf(key())))
        assertEquals(
            listOf(
                listOf("1", "create store", "true"),
                listOf("2", "keep detail", "true"),
                listOf("3", "baseline acceptances", "true"),
                listOf("4", "known pairs", "true"),
                listOf("5", "run attempts", "true"),
                listOf("6", "attempt trouble and sweep setting", "true"),
            ),
            query("SELECT version, description, CAST(success AS text) FROM flyway_schema_history ORDER BY installed_rank"),
        )
        assertEquals(
            listOf(
                "baseline_acceptances", "baselines", "checks", "findings", "flyway_schema_history", "known_pairs", "measurements",
                "results", "run_attempts", "runs", "thresholds",
            ),
            query("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' ORDER BY 1").map { it.single() },
        )
        // A second store on the same database finds it migrated and changes nothing.
        assertEquals(emptyMap(), PostgresStore.connect(url, PostgresTestSupport.PASSWORD).baselines(setOf(key())))
        assertEquals(6, query("SELECT version FROM flyway_schema_history").size)
    }

    @Test
    fun `no keys is an empty answer that never connects`() {
        val nowhere = PostgresStore.connect(StoreUrl.parse("jdbc:postgresql://127.0.0.1:1/anubis"), "unused")
        assertEquals(emptyMap(), nowhere.baselines(emptySet()))
    }

    @Test
    fun `a kept run reads back row for row`() {
        val withBaseline = result(7.0, baselines = Baselines.Known(mapOf(key() to 9.0)))
        val noProvenance = result(3.0, repo = RepoRef.of("https://github.com/acme/gadgets"), provenance = null)
        val notApplicable = Evaluator.evaluate(
            RepoRef.of("https://github.com/acme/empty"),
            ratcheted,
            emptyList(),
            notApplicable = mapOf(CheckId("suppressions") to "no Kotlin"),
        )
        val kept = store.record(run(withBaseline, noProvenance, notApplicable.copy(commit = null), id = "run-a"), RunKind.DUE)

        // Two results measured two measurements each; the ratchets of the two measured repos set their first baselines.
        assertEquals(Recorded(results = 3, baselines = 2), kept)
        assertEquals(
            listOf(listOf("run-a", "DUE", "0.15.0", started.toEpochMilli().toString(), finished.toEpochMilli().toString())),
            query("SELECT run_id, kind, anubis_version, started_at, finished_at FROM runs"),
        )
        assertEquals(
            listOf(
                listOf("https://github.com/acme/empty", "conv.v1", "NOT_APPLICABLE", null, null),
                listOf("https://github.com/acme/gadgets", "conv.v1", "PASS", "100", null),
                listOf("https://github.com/acme/widgets", "conv.v1", "PASS", "100", null),
            ),
            query("SELECT repo, pack, verdict, score, commit_sha FROM results ORDER BY repo"),
        )
        assertEquals(
            listOf(
                listOf("https://github.com/acme/gadgets", "suppressions", "count", "3", "count", "LOWER_IS_BETTER", null, null, null),
                listOf(
                    "https://github.com/acme/gadgets", "suppressions", "unjustified", "0", "count", "HIGHER_IS_BETTER", null, null, null,
                ),
                listOf(
                    "https://github.com/acme/widgets", "suppressions", "count", "7", "count", "LOWER_IS_BETTER", "9",
                    "suppressions-scan", "1.2",
                ),
                listOf(
                    "https://github.com/acme/widgets", "suppressions", "unjustified", "0", "count", "HIGHER_IS_BETTER", null,
                    "suppressions-scan", "1.2",
                ),
            ),
            query(
                "SELECT r.repo, m.check_id, m.name, m.value, m.unit, m.direction, m.baseline, m.provenance_source, m.provenance_version " +
                    "FROM measurements m JOIN results r ON r.id = m.result_id ORDER BY r.repo, m.name",
            ),
        )
        assertEquals(
            listOf(
                listOf("https://github.com/acme/gadgets", "conv.v1", "suppressions", "count", "3", "LOWER_IS_BETTER", "run-a"),
                listOf("https://github.com/acme/widgets", "conv.v1", "suppressions", "count", "7", "LOWER_IS_BETTER", "run-a"),
            ),
            query("SELECT repo, pack, check_id, measurement, value, direction, run_id FROM baselines ORDER BY repo"),
        )
        assertEquals(listOf(listOf(finished.toEpochMilli().toString())), query("SELECT DISTINCT set_at FROM baselines"))
    }

    /** A pack of four checks: one measured (with findings), one that failed, one that does not apply, and a ratchet to judge. */
    private val detailed = pack(
        "detail.v1",
        ratchet("suppressions", "count"),
        atMost("suppressions", "unjustified", 0.0),
        atLeast("docs", "coverage", 80.0),
        atLeast("gone", "x", 1.0),
    )

    private fun detailedResult(repo: RepoRef, baselines: Baselines, findings: List<Finding> = emptyList()): PackResult {
        val measured = CheckOutcome(
            listOf(measurement("count", 7.0, Direction.LOWER_IS_BETTER), measurement("unjustified", 0.0)),
            findings,
            Provenance("suppressions-scan", "1.2"),
        )
        return Evaluator.evaluate(
            repo,
            detailed,
            listOf(CheckResult(CheckId("suppressions"), measured, 12), CheckResult(CheckId("docs"), CheckOutcome.failed("no source"), 5)),
            notApplicable = mapOf(CheckId("gone") to "no Kotlin"),
            baselines = baselines,
        )
    }

    @Test
    fun `a kept result keeps its checks, thresholds and findings`() {
        val findings = listOf(
            Finding("src/A.kt", 3, Severity.HIGH, "an unexplained suppression"),
            Finding("src/B.kt", null, Severity.LOW, "a whole-file one"),
        )
        val gadgets = RepoRef.of("https://github.com/acme/gadgets")
        // widgets: a ratchet with no baseline yet; gadgets: baselines that could not be read.
        val widgets = detailedResult(repo, Baselines.NONE, findings)
        store.record(run(widgets, detailedResult(gadgets, Baselines.Unreadable("the store was down"))), RunKind.DUE)

        assertEquals(
            listOf(
                listOf("https://github.com/acme/gadgets", "docs", "5", "no source", null, null, null, "0"),
                listOf("https://github.com/acme/gadgets", "gone", null, null, "no Kotlin", null, null, "0"),
                listOf("https://github.com/acme/gadgets", "suppressions", "12", null, null, "suppressions-scan", "1.2", "0"),
                listOf("https://github.com/acme/widgets", "docs", "5", "no source", null, null, null, "0"),
                listOf("https://github.com/acme/widgets", "gone", null, null, "no Kotlin", null, null, "0"),
                listOf("https://github.com/acme/widgets", "suppressions", "12", null, null, "suppressions-scan", "1.2", "2"),
            ),
            query(
                "SELECT r.repo, c.check_id, c.duration_ms, c.error, c.not_applicable, c.provenance_source, c.provenance_version, " +
                    "c.finding_count FROM checks c JOIN results r ON r.id = c.result_id ORDER BY r.repo, c.check_id",
            ),
        )
        val thresholdColumns = "t.ordinal, t.check_id, t.measurement, t.bound_kind, t.bound_limit, t.value, t.margin, t.outcome, t.reason"
        assertEquals(
            listOf(
                listOf("0", "suppressions", "count", "RATCHET", null, "7", null, "HOLDS", null),
                listOf("1", "suppressions", "unjustified", "AT_MOST", "0", "0", "0", "HOLDS", null),
                listOf("2", "docs", "coverage", "AT_LEAST", "80", null, null, "UNMEASURED", null),
                listOf("3", "gone", "x", "AT_LEAST", "1", null, null, "NOT_APPLICABLE", "no Kotlin"),
            ),
            query(
                "SELECT $thresholdColumns FROM thresholds t JOIN results r ON r.id = t.result_id " +
                    "WHERE r.repo LIKE '%widgets' ORDER BY t.ordinal",
            ),
        )
        assertEquals(
            listOf(
                listOf("0", "suppressions", "count", "RATCHET", null, "7", null, "UNMEASURED", "the store was down"),
                listOf("1", "suppressions", "unjustified", "AT_MOST", "0", "0", "0", "HOLDS", null),
                listOf("2", "docs", "coverage", "AT_LEAST", "80", null, null, "UNMEASURED", null),
                listOf("3", "gone", "x", "AT_LEAST", "1", null, null, "NOT_APPLICABLE", "no Kotlin"),
            ),
            query(
                "SELECT $thresholdColumns FROM thresholds t JOIN results r ON r.id = t.result_id " +
                    "WHERE r.repo LIKE '%gadgets' ORDER BY t.ordinal",
            ),
        )
        assertEquals(
            listOf(
                listOf("suppressions", "0", "src/A.kt", "3", "HIGH", "an unexplained suppression"),
                listOf("suppressions", "1", "src/B.kt", null, "LOW", "a whole-file one"),
            ),
            query("SELECT check_id, ordinal, path, line, severity, message FROM findings ORDER BY check_id, ordinal"),
        )
    }

    @Test
    fun `a check keeps its first 200 findings and counts them all`() {
        val many = (1..205).map { Finding("src/F$it.kt", it, Severity.MEDIUM, "finding $it") }
        store.record(run(detailedResult(repo, Baselines.NONE, many)), RunKind.DUE)
        assertEquals(listOf(listOf("205")), query("SELECT finding_count FROM checks WHERE check_id = 'suppressions'"))
        assertEquals(listOf(listOf("200", "0", "199")), query("SELECT count(*), min(ordinal), max(ordinal) FROM findings"))
        assertEquals(listOf(listOf("src/F200.kt")), query("SELECT path FROM findings WHERE ordinal = 199"))
    }

    @Test
    fun `a store a 0 point 15 run was kept in is upgraded, its rows intact and without detail`() {
        val old = PostgresTestSupport.newDatabase()
        Flyway.configure().dataSource(PostgresTestSupport.jdbcUrl(old), PostgresTestSupport.USER, PostgresTestSupport.PASSWORD)
            .locations("classpath:db/migration").target("1").load().migrate()
        PostgresTestSupport.connect(old).use { connection ->
            connection.createStatement().use {
                it.execute("INSERT INTO runs VALUES ('run-old', 'DUE', '0.15.0', 1, 2)")
                it.execute(
                    "INSERT INTO results (run_id, repo, pack, verdict, score) " +
                        "VALUES ('run-old', 'https://github.com/acme/widgets', 'conv.v1', 'PASS', 100)",
                )
            }
        }
        val upgraded = PostgresStore.connect(PostgresTestSupport.storeUrl(old), PostgresTestSupport.PASSWORD)
        // The result the 0.15.0 CLI kept (no detail) is still the last time.
        assertEquals(
            Recorded(1, 1, mapOf(repo.address to conv to 100)),
            upgraded.record(run(result(4.0), id = "run-new"), RunKind.DUE),
        )
        fun rows(sql: String) = PostgresTestSupport.connect(old).use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { rows -> buildList { while (rows.next()) add(rows.getString(1)) } }
            }
        }
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), rows("SELECT version FROM flyway_schema_history ORDER BY installed_rank"))
        assertEquals(listOf("run-old", "run-new"), rows("SELECT run_id FROM results ORDER BY id"))
        // The old result has no detail rows; the new one has them.
        assertEquals(
            listOf("run-new"),
            rows("SELECT DISTINCT r.run_id FROM results r JOIN thresholds t ON t.result_id = r.id"),
        )
        assertEquals(listOf("run-new"), rows("SELECT DISTINCT r.run_id FROM results r JOIN checks c ON c.result_id = r.id"))
    }

    @Test
    fun `a 0 point 15 CLI, which knows only V1, keeps working on a store already at V2`() {
        val migrated = PostgresTestSupport.newDatabase()
        PostgresStore.connect(PostgresTestSupport.storeUrl(migrated), PostgresTestSupport.PASSWORD).record(run(result(1.0)), RunKind.DUE)
        val v1Only = Files.createTempDirectory("anubis-v1-only")
        try {
            val repoRoot = File(System.getProperty("repo.root"))
            Files.copy(
                repoRoot.resolve("core/src/main/resources/db/migration/V1__create_store.sql").toPath(),
                v1Only.resolve("V1__create_store.sql"),
            )
            // Configured as the store's migrate() is, over the migrations the older release shipped.
            val older = Flyway.configure()
                .dataSource(PostgresTestSupport.jdbcUrl(migrated), PostgresTestSupport.USER, PostgresTestSupport.PASSWORD)
                .locations("filesystem:$v1Only")
                .ignoreMigrationPatterns("*:future")
                .cleanDisabled(true)
                .load()
            assertEquals(0, older.migrate().migrationsExecuted)
            older.validate()
        } finally {
            v1Only.toFile().deleteRecursively()
        }
    }

    /** The counts of what was kept: the scores it compared with have their own tests. */
    private fun Recorded.withoutPrevious() = copy(previous = emptyMap())

    private val conv = PackId("conv.v1")

    @Test
    fun `a kept run answers the score each result had last time, from either run kind`() {
        val breaking = Baselines.Known(mapOf(key() to 1.0))
        val first = store.record(run(result(5.0)), RunKind.DUE)
        assertEquals(emptyMap(), first.previous)
        assertEquals(listOf(listOf("100")), query("SELECT score FROM results"))

        // The second run sees the first's score; its own is lower, because the ratchet breaks.
        val second = store.record(run(result(5.0, baselines = breaking)), RunKind.SWEEP)
        assertEquals(mapOf(repo.address to conv to 100), second.previous)
        val lower = query("SELECT score FROM results ORDER BY id DESC LIMIT 1").single().single()!!.toInt()
        assertTrue(lower < 100, "$lower")

        // The newest wins, whichever kind kept it.
        assertEquals(mapOf(repo.address to conv to lower), store.record(run(result(5.0)), RunKind.DUE).previous)
    }

    @Test
    fun `results without a score, other repos and other packs are not the last time`() {
        val other = RepoRef.of("https://github.com/acme/gadgets")
        val elsewhere = Evaluator.evaluate(
            repo,
            pack("conv.v2", atMost("suppressions", "count", 1.0)),
            listOf(CheckResult(CheckId("suppressions"), CheckOutcome(listOf(measurement("count", 5.0))), 1)),
        )
        assertEquals(0, elsewhere.score)
        store.record(run(result(5.0), result(5.0, repo = other), elsewhere), RunKind.DUE)
        val notApplicable = Evaluator.evaluate(repo, ratcheted, emptyList(), notApplicable = mapOf(CheckId("suppressions") to "no Kotlin"))
        assertEquals(null, notApplicable.score)
        val skipped = store.record(run(notApplicable), RunKind.DUE)
        assertEquals(mapOf(repo.address to conv to 100), skipped.previous)

        val third = store.record(run(result(5.0), result(5.0, repo = RepoRef.of("https://github.com/acme/new"))), RunKind.DUE)
        // The newest earlier result of this repo and pack (the not-applicable one) has no score: the one before it is still the last time.
        // Neither the other repo's score nor the other pack's is the last time of this one; a repo with no history has no entry.
        assertEquals(mapOf(repo.address to conv to 100), third.previous)
        val onlyElsewhere = store.record(run(elsewhere), RunKind.DUE)
        assertEquals(mapOf(repo.address to PackId("conv.v2") to elsewhere.score!!), onlyElsewhere.previous)
        // A pair that never had a scored result has no entry.
        assertEquals(emptyMap(), store.record(run(notApplicable.copy(pack = PackId("conv.v3"))), RunKind.DUE).previous)
    }

    @Test
    fun `the newest run of a kind is the one that started last, whichever was kept last, and a kind never kept has none`() {
        fun keep(id: String, kind: RunKind, start: String) =
            store.record(Run(RunId(id), "0.22.0", Instant.parse(start), Instant.parse(start).plusSeconds(300), listOf(result(1.0))), kind)

        assertEquals(null, store.newestRunStart(RunKind.SWEEP), "an empty store has none")
        keep("due-1", RunKind.DUE, "2026-12-08T10:00:00Z")
        assertEquals(null, store.newestRunStart(RunKind.SWEEP), "a due run is no sweep")
        keep("sweep-2", RunKind.SWEEP, "2026-12-08T10:05:00.250Z")
        keep("sweep-1", RunKind.SWEEP, "2026-12-07T10:05:00Z")
        keep("due-2", RunKind.DUE, "2026-12-08T11:00:00Z")
        // The start (to the millisecond), not the order the runs were kept in; each kind has its own.
        assertEquals(Instant.parse("2026-12-08T10:05:00.250Z"), store.newestRunStart(RunKind.SWEEP))
        assertEquals(Instant.parse("2026-12-08T11:00:00Z"), store.newestRunStart(RunKind.DUE))
        assertEquals(4, query("SELECT count(*) FROM runs").single().single()!!.toInt(), "a read keeps nothing")
    }

    private fun attempt(
        kind: RunKind,
        start: String,
        exitCode: Int = 0,
        kept: Pair<Int, String>? = null,
        note: String? = null,
    ) = RunAttempt(kind, Instant.parse(start), Instant.parse(start).plusMillis(1_500), exitCode, kept?.first ?: 0, kept?.second, note)

    @Test
    fun `an attempt reads back row for row, with or without a run and a note, its trouble and its sweep setting`() {
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T10:00:00Z", kept = 2 to "run-1").copy(sweepHours = 24, intervalSeconds = 3600))
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T10:05:00.250Z", exitCode = 3, note = "store: connection refused"))
        val refused = attempt(RunKind.DUE, "2026-12-08T11:00:00Z", exitCode = 1, note = "toadie: refused")
        store.recordAttempt(refused.copy(trouble = true, sweepHours = 0, intervalSeconds = 10_800))
        assertEquals(
            listOf(
                listOf("DUE", "1796724000000", "1796724001500", "0", "2", "run-1", null, "false", "24", "3600"),
                listOf("SWEEP", "1796724300250", "1796724301750", "3", "0", null, "store: connection refused", "false", null, null),
                listOf("DUE", "1796727600000", "1796727601500", "1", "0", null, "toadie: refused", "true", "0", "10800"),
            ),
            query(
                "SELECT kind, started_at, finished_at, exit_code, results, run_id, note, CAST(trouble AS text), sweep_hours, " +
                    "interval_seconds FROM run_attempts ORDER BY id",
            ),
        )
        assertEquals(0, query("SELECT count(*) FROM runs").single().single()!!.toInt(), "an attempt keeps no run")
    }

    /** When the attempts of [kind] started, oldest first. */
    private fun startsOf(kind: RunKind): List<Instant> =
        query("SELECT started_at FROM run_attempts WHERE kind = '${kind.name}' ORDER BY started_at")
            .map { Instant.ofEpochMilli(it.single()!!.toLong()) }

    @Test
    fun `an insert deletes the attempts of its own kind older than 90 days, in the same transaction, and no other`() {
        val old = Instant.parse("2026-08-01T10:00:00Z")
        val edge = Instant.parse("2026-09-09T10:00:00Z")
        store.recordAttempt(attempt(RunKind.DUE, "2026-08-01T10:00:00Z"))
        store.recordAttempt(attempt(RunKind.DUE, "2026-09-09T09:59:59Z"))
        store.recordAttempt(attempt(RunKind.DUE, "2026-09-09T10:00:00Z"))
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-08-01T10:00:00Z"))
        assertEquals(4, query("SELECT count(*) FROM run_attempts").single().single()!!.toInt(), "nothing is old enough yet")

        // 90 days before 2026-12-08T10:00:00Z is 2026-09-09T10:00:00Z: the row at that instant stays, the one a second before goes.
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T10:00:00Z"))
        assertEquals(listOf(edge, Instant.parse("2026-12-08T10:00:00Z")), startsOf(RunKind.DUE))
        assertEquals(listOf(old), startsOf(RunKind.SWEEP), "the sweep's old row is not a due run's to delete")

        // The sweep's own next insert prunes the sweep's old row.
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T10:05:00Z"))
        assertEquals(listOf(Instant.parse("2026-12-08T10:05:00Z")), startsOf(RunKind.SWEEP))
    }

    @Test
    fun `an attempt that cannot be inserted is a StoreException and leaves no row, nor deletes any`() {
        store.recordAttempt(attempt(RunKind.DUE, "2026-01-01T10:00:00Z"))
        // A note over the column's own bound cannot be built; a database error is: the store refuses a NUL in text.
        val refused = attempt(RunKind.DUE, "2026-12-08T10:00:00Z", note = "a\u0000b")
        assertFailsWith<StoreException> { store.recordAttempt(refused) }
        assertEquals(1, query("SELECT count(*) FROM run_attempts").single().single()!!.toInt(), "the old row stays: one transaction")
    }

    @Test
    fun `a commit and a score are kept when the result has them`() {
        store.record(run(result(1.0).copy(commit = "0123abcd")), RunKind.SWEEP)
        assertEquals(listOf(listOf("SWEEP", "0123abcd")), query("SELECT kind, commit_sha FROM runs, results"))
    }

    @Test
    fun `the first value sets a baseline and only a strictly better one advances it, when lower is better`() {
        assertEquals(Recorded(1, 1), store.record(run(result(10.0)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("10", "run-1")), baselineOf())

        assertEquals(Recorded(1, 1), store.record(run(result(8.0)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("8", "run-2")), baselineOf())

        assertEquals(Recorded(1, 0), store.record(run(result(8.0)), RunKind.DUE).withoutPrevious())
        assertEquals(Recorded(1, 0), store.record(run(result(11.0)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("8", "run-2")), baselineOf())
    }

    @Test
    fun `the first value sets a baseline and only a strictly better one advances it, when higher is better`() {
        val higher = Direction.HIGHER_IS_BETTER
        assertEquals(Recorded(1, 1), store.record(run(result(80.0, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(Recorded(1, 1), store.record(run(result(85.5, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(Recorded(1, 0), store.record(run(result(85.5, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(Recorded(1, 0), store.record(run(result(70.0, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("85.5", "run-2")), baselineOf())
    }

    @Test
    fun `a baseline advances whatever the verdict, and a worse run is still kept`() {
        store.record(run(result(10.0)), RunKind.DUE)
        val judged = Baselines.Known(mapOf(key() to 10.0))
        val failing = result(12.0, baselines = judged)
        assertEquals(listOf(listOf("FAIL")), listOf(listOf(failing.verdict.name)))
        assertEquals(Recorded(1, 0), store.record(run(failing), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("2")), query("SELECT count(*) FROM results"))
        assertEquals(listOf(listOf("12", "10")), query("SELECT value, baseline FROM measurements WHERE name = 'count' AND value = 12"))
    }

    @Test
    fun `a failing run whose ratcheted value improved still advances the baseline`() {
        store.record(run(result(10.0)), RunKind.DUE)
        val measured = CheckOutcome(listOf(measurement("count", 5.0, Direction.LOWER_IS_BETTER), measurement("unjustified", 1.0)))
        val failing = Evaluator.evaluate(
            repo, ratcheted, listOf(CheckResult(CheckId("suppressions"), measured, 12)), baselines = Baselines.Known(mapOf(key() to 10.0)),
        )
        assertEquals("FAIL", failing.verdict.name)
        assertEquals(Recorded(1, 1), store.record(run(failing), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("5", "LOWER_IS_BETTER")), query("SELECT value, direction FROM baselines WHERE measurement = 'count'"))
    }

    @Test
    fun `a baseline whose direction changed is reset to the new value, then judged the new way`() {
        store.record(run(result(10.0)), RunKind.DUE)
        val higher = Direction.HIGHER_IS_BETTER
        assertEquals(Recorded(1, 1), store.record(run(result(5.0, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("5", "HIGHER_IS_BETTER")), query("SELECT value, direction FROM baselines WHERE measurement = 'count'"))
        assertEquals(Recorded(1, 0), store.record(run(result(4.0, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(Recorded(1, 1), store.record(run(result(6.0, higher)), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("6", "run-4")), baselineOf())
    }

    @Test
    fun `a ratchet that was not measured moves nothing`() {
        store.record(run(result(10.0)), RunKind.DUE)
        val failedCheck = CheckResult(CheckId("suppressions"), CheckOutcome.failed("no source"), 1)
        val unmeasured = Evaluator.evaluate(repo, ratcheted, listOf(failedCheck))
        assertEquals(Recorded(1, 0), store.record(run(unmeasured), RunKind.DUE).withoutPrevious())
        // Baselines that could not be read leave the ratchet unmeasured even though the check measured a better value.
        val unreadable = result(1.0, baselines = Baselines.Unreadable("the store was down"))
        assertEquals(Recorded(1, 0), store.record(run(unreadable), RunKind.DUE).withoutPrevious())
        assertEquals(listOf(listOf("10", "run-1")), baselineOf())
        assertEquals(listOf(listOf("1", null)), query("SELECT value, baseline FROM measurements WHERE name = 'count' AND value = 1"))
        assertEquals(listOf(listOf("2")), query("SELECT count(*) FROM measurements WHERE name = 'count'"))
    }

    @Test
    fun `baselines answers only the keys asked, of the repos and packs asked`() {
        val other = RepoRef.of("https://github.com/acme/gadgets")
        store.record(run(result(10.0), result(20.0, repo = other)), RunKind.DUE)
        assertEquals(mapOf(key() to 10.0), store.baselines(setOf(key())))
        assertEquals(mapOf(key() to 10.0, key(other) to 20.0), store.baselines(setOf(key(), key(other))))
        assertEquals(emptyMap(), store.baselines(setOf(key(name = "unjustified"))))
        assertEquals(emptyMap(), store.baselines(setOf(key(RepoRef.of("https://github.com/acme/none")))))
    }

    @Test
    fun `the same run twice is refused and nothing of the second call stays`() {
        store.record(run(result(10.0), id = "run-x"), RunKind.DUE)
        val before = keptTables.map { query("SELECT count(*) FROM $it") }
        val refused = assertFailsWith<StoreException> { store.record(run(result(5.0), id = "run-x"), RunKind.DUE) }
        assertTrue(refused.message.orEmpty().startsWith("the store at $url could not keep the run: "), refused.message)
        assertEquals(1, refused.message.orEmpty().lines().size)
        assertEquals(before, keptTables.map { query("SELECT count(*) FROM $it") })
        assertEquals(listOf(listOf("10", "run-x")), baselineOf())
    }

    @Test
    fun `a failure after the run row is written rolls the whole run back`() {
        val twice = run(result(4.0), result(5.0), id = "run-y")
        val refused = assertFailsWith<StoreException> { store.record(twice, RunKind.DUE) }
        assertTrue("could not keep the run" in refused.message.orEmpty())
        keptTables.forEach {
            assertEquals(listOf(listOf("0")), query("SELECT count(*) FROM $it"), it)
        }
    }

    @Test
    fun `an address nothing listens on is a StoreException that names the store and nothing else`() {
        val dead = PostgresStore.connect(StoreUrl.parse("jdbc:postgresql://localhost:1/anubis"), "hunter2")
        val error = assertFailsWith<StoreException> { dead.baselines(setOf(key())) }
        val prefix = "the store at jdbc:postgresql://localhost:1/anubis could not read the baselines: "
        assertTrue(error.message.orEmpty().startsWith(prefix), error.message)
        assertEquals(1, error.message.orEmpty().lines().size)
        assertFailsWith<StoreException> { dead.record(run(result(1.0)), RunKind.DUE) }
        val newest = assertFailsWith<StoreException> { dead.newestRunStart(RunKind.SWEEP) }
        val reading = "the store at jdbc:postgresql://localhost:1/anubis could not read the newest run: "
        assertTrue(newest.message.orEmpty().startsWith(reading), newest.message)
    }

    @Test
    fun `a wrong password is a StoreException that does not hold the password`() {
        val wrong = PostgresStore.connect(url, "not-the-password-1")
        val error = assertFailsWith<StoreException> { wrong.baselines(setOf(key())) }
        val message = error.message.orEmpty()
        assertTrue("not-the-password-1" !in message && PostgresTestSupport.PASSWORD !in message, message)
        assertTrue("password" in error.message.orEmpty() || "authentication" in error.message.orEmpty(), error.message)
    }

    @Test
    fun `a call writes nothing to stdout or stderr`() {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val (stdout, stderr) = System.out to System.err
        System.setOut(PrintStream(out, true))
        System.setErr(PrintStream(err, true))
        try {
            store.record(run(result(10.0)), RunKind.DUE)
            store.baselines(setOf(key()))
        } finally {
            System.setOut(stdout)
            System.setErr(stderr)
        }
        assertEquals("", out.toString())
        assertEquals("", err.toString())
    }

    @Test
    fun `a read blocked on a lock ends within the call time-out and the next call answers once the lock is gone`() {
        store.record(run(result(10.0)), RunKind.DUE)
        val impatient = PostgresStore.connect(url, PostgresTestSupport.PASSWORD, timeouts(call = Duration.ofSeconds(2)))
        assertEquals(mapOf(key() to 10.0), impatient.baselines(setOf(key())))
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("LOCK TABLE baselines IN ACCESS EXCLUSIVE MODE") }
            val begin = System.nanoTime()
            val error = assertFailsWith<StoreException> { impatient.baselines(setOf(key())) }
            val took = Duration.ofNanos(System.nanoTime() - begin)
            assertEquals("the store at $url did not read the baselines within 2000 ms", error.message)
            assertTrue(took < Duration.ofSeconds(10), "took $took")
            locker.rollback()
        }
        assertEquals(mapOf(key() to 10.0), impatient.baselines(setOf(key())))
    }

    @Test
    fun `a write blocked on a lock says the run may have been kept`() {
        store.baselines(setOf(key()))
        val impatient = PostgresStore.connect(url, PostgresTestSupport.PASSWORD, timeouts(call = Duration.ofSeconds(2)))
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("LOCK TABLE runs IN ACCESS EXCLUSIVE MODE") }
            val error = assertFailsWith<StoreException> { impatient.record(run(result(1.0)), RunKind.DUE) }
            assertEquals("the store at $url did not keep the run within 2000 ms (it may have been kept)", error.message)
            locker.rollback()
        }
    }

    @Test
    fun `the server cancels a statement that outlasts the statement time-out`() {
        store.baselines(setOf(key()))
        val strict = PostgresStore.connect(url, PostgresTestSupport.PASSWORD, timeouts(statement = Duration.ofSeconds(1)))
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("LOCK TABLE baselines IN ACCESS EXCLUSIVE MODE") }
            val error = assertFailsWith<StoreException> { strict.baselines(setOf(key())) }
            assertTrue("statement timeout" in error.message.orEmpty(), error.message)
            locker.rollback()
        }
    }

    @Test
    fun `a keep waits for a held keep lock, and the next keep's previous scores see what the one before kept`() {
        store.baselines(setOf(key()))
        val keys = Pair(repo.address, PackId("conv.v1"))
        val first = result(5.0)
        val second = result(8.0)
        val answers = ConcurrentHashMap<String, Recorded>()
        val keepers = PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)") }
            val threads = listOf("a" to first, "b" to second).map { (name, kept) ->
                Thread { answers[name] = store.record(run(kept, id = "run-$name"), RunKind.DUE) }.apply { start() }
            }
            // Both keeps are waiting on the lock: nothing is kept while it is held.
            val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
            while (query("SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted").single().single() != "2") {
                assertTrue(System.nanoTime() < deadline, "the keeps never waited on the lock")
                Thread.sleep(50)
            }
            assertEquals(emptyList(), query("SELECT run_id FROM runs"))
            locker.rollback()
            threads
        }
        keepers.forEach { it.join(Duration.ofSeconds(60).toMillis()) }
        assertEquals(setOf("a", "b"), answers.keys)
        // Serialised: whichever keep ran second read the score of the one that ran first, and the first read none.
        val later = answers.entries.single { keys in it.value.previous }
        val earlier = answers.entries.single { keys !in it.value.previous }
        assertEquals(if (earlier.key == "a") first.score else second.score, later.value.previous.getValue(keys))
        assertEquals(listOf(earlier.key, later.key).map { "run-$it" }, query("SELECT run_id FROM results ORDER BY id").map { it.single() })
    }

    @Test
    fun `a keep that waits on a held keep lock longer than the statement time-out is a StoreException and keeps nothing`() {
        store.baselines(setOf(key()))
        val strict = PostgresStore.connect(url, PostgresTestSupport.PASSWORD, timeouts(statement = Duration.ofSeconds(1)))
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)") }
            val error = assertFailsWith<StoreException> { strict.record(run(result(1.0)), RunKind.DUE) }
            assertTrue("statement timeout" in error.message.orEmpty(), error.message)
            locker.rollback()
        }
        assertEquals(emptyList(), query("SELECT run_id FROM runs"))
        assertEquals(1, strict.record(run(result(1.0)), RunKind.DUE).results)
    }

    @Test
    fun `time-outs below a second for a connection or a statement are refused`() {
        val ok = Duration.ofSeconds(1)
        assertEquals(StoreTimeouts(ok, ok, Duration.ofMillis(1)), StoreTimeouts(ok, ok, Duration.ofMillis(1)))
        assertFailsWith<IllegalArgumentException> { StoreTimeouts(Duration.ofMillis(999), ok, ok) }
        assertFailsWith<IllegalArgumentException> { StoreTimeouts(ok, Duration.ZERO, ok) }
        assertFailsWith<IllegalArgumentException> { StoreTimeouts(ok, ok, Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { StoreTimeouts(ok, ok, Duration.ofSeconds(-1)) }
        assertEquals(listOf(5L, 30L, 60L), StoreTimeouts.DEFAULT.let { listOf(it.connect, it.statement, it.call) }.map { it.toSeconds() })
    }

    private fun timeouts(statement: Duration = Duration.ofSeconds(30), call: Duration = Duration.ofSeconds(60)) =
        StoreTimeouts(connect = Duration.ofSeconds(5), statement = statement, call = call)
}
