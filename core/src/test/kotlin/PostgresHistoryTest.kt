package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.KeptMeasurement
import ch.nokillswit.anubis.store.KeptOverview
import ch.nokillswit.anubis.store.KeptPairTrend
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.AttemptFacts
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.RunnerAttempts
import ch.nokillswit.anubis.store.StoreCalls
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreTimeouts
import ch.nokillswit.anubis.store.StoreUrl
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PostgresHistoryTest {
    private val database = PostgresTestSupport.newDatabase()
    private val url = PostgresTestSupport.storeUrl(database)
    private val store = PostgresStore.connect(url, PostgresTestSupport.PASSWORD)

    // Read as the owner here: the role's own reads are `ReportRoleTest`'s.
    private val history = PostgresHistory.connect(url, PostgresTestSupport.PASSWORD, user = PostgresTestSupport.USER)

    private val widgets = RepoRef.of("https://github.com/acme/widgets")
    private val gadgets = RepoRef.of("https://github.com/acme/gadgets")
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"), atMost("suppressions", "unjustified", 0.0))
    private val conv = PackId("conv.v1")
    private val t0 = Instant.parse("2026-12-07T10:00:00Z")

    private fun key(repo: RepoRef) = BaselineKey(repo.address, conv, MeasurementRef(CheckId("suppressions"), "count"))

    private fun result(repo: RepoRef, count: Double = 5.0, baselines: Baselines = Baselines.NONE): PackResult {
        val measured = CheckOutcome(
            listOf(measurement("count", count, Direction.LOWER_IS_BETTER), measurement("unjustified", 0.0)),
            provenance = Provenance("suppressions-scan", "1.2"),
        )
        return Evaluator.evaluate(repo, ratcheted, listOf(CheckResult(CheckId("suppressions"), measured, 12)), baselines = baselines)
    }

    /** A result with no score: the pack's one check does not apply. */
    private fun notApplicable(repo: RepoRef) =
        Evaluator.evaluate(repo, ratcheted, emptyList(), notApplicable = mapOf(CheckId("suppressions") to "no Kotlin"))

    private fun run(id: String, startedHoursAfter: Long, vararg results: PackResult): Run {
        val started = t0.plus(Duration.ofHours(startedHoursAfter))
        return Run(RunId(id), "0.16.0", started, started.plusMillis(9_250), results.toList())
    }

    private fun exec(vararg sql: String) = PostgresTestSupport.connect(database).use { connection ->
        connection.createStatement().use { statement -> sql.forEach { statement.execute(it) } }
    }

    /** Four runs over two repos, as the hourly runner would keep them; the ids are in the order they were kept. */
    private fun keepFourRuns(): List<Map<Pair<String, PackId>, Int>> {
        val breaking = Baselines.Known(mapOf(key(widgets) to 1.0))
        return listOf(
            store.record(run("run-1", 0, result(widgets), result(gadgets)), RunKind.DUE),
            store.record(run("run-2", 1, result(widgets, baselines = breaking)), RunKind.SWEEP),
            store.record(run("run-3", 2, result(widgets), notApplicable(gadgets)), RunKind.DUE),
            store.record(run("run-4", 3, result(gadgets)), RunKind.DUE),
        ).map { it.previous }
    }

    @Test
    fun `a database nobody migrated has no schema version, and its reads are a StoreException`() {
        assertNull(history.schemaVersion())
        assertFailsWith<StoreException> { history.runs(0, 10) }
        assertFailsWith<StoreException> { history.run(RunId("run-1")) }
        assertFailsWith<StoreException> { history.result(1) }
        assertFailsWith<StoreException> { history.trend(1, 5) }
        assertFailsWith<StoreException> { history.overview(10) }
        assertFailsWith<StoreException> { history.pairTrend(widgets, conv, 0, 10) }
        assertFailsWith<StoreException> { history.adoptions() }
    }

    @Test
    fun `the adoptions are the distinct rules of the known pairs per pack, sorted, and a pack no pair names is absent`() {
        assertNull(store.newestRunStart(RunKind.DUE)) // the store's first call migrates the database
        assertEquals(emptyMap(), history.adoptions())

        val docs = PackId("docs.v1")
        val deps = PackId("deps.v1")
        fun pair(rule: String, pack: PackId, entity: Long) = KnownPair(PairKey(rule, pack, entity), widgets.address)
        store.rememberPairs(
            listOf(
                pair("ADR-0031", docs, 21), pair("ADR-0007", docs, 21), pair("ADR-0031", docs, 22), pair("ADR-0012", deps, 23),
            ),
            t0,
        )

        assertEquals(mapOf(deps to listOf("ADR-0012"), docs to listOf("ADR-0007", "ADR-0031")), history.adoptions())

        // A pair 6.9 said is gone is forgotten, and its rule leaves the page with it.
        store.forgetPairs(listOf(PairKey("ADR-0012", deps, 23), PairKey("ADR-0007", docs, 21)))
        assertEquals(mapOf(docs to listOf("ADR-0031")), history.adoptions())
    }

    private fun attempt(kind: RunKind, start: String, exitCode: Int = 0, kept: Pair<Int, String>? = null, note: String? = null) =
        RunAttempt(kind, Instant.parse(start), Instant.parse(start).plusSeconds(2), exitCode, kept?.first ?: 0, kept?.second, note)

    @Test
    fun `a store that was never migrated, or is older than V6, has no attempts to read, which is not a failure`() {
        assertEquals(RunnerAttempts.NONE, history.runnerAttempts())

        // V5's schema: the store migrated, then V6's column gone as if it never came: the attempts are there, and unreadable as V6's.
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T10:00:00Z"))
        exec("ALTER TABLE run_attempts DROP COLUMN interval_seconds")
        assertEquals(RunnerAttempts.NONE, history.runnerAttempts())

        // V4's schema: the V5 table gone as if it never came.
        exec("DROP TABLE run_attempts")
        assertEquals(RunnerAttempts.NONE, history.runnerAttempts())
    }

    @Test
    fun `a run with trouble is an error whatever its exit code, so a FAIL with a refused report counts three times in a row`() {
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T07:00:00Z"))
        listOf("08", "09", "10").forEach {
            val refused = attempt(RunKind.DUE, "2026-12-08T$it:00:00Z", exitCode = 1, note = "toadie: refused")
            store.recordAttempt(refused.copy(trouble = true, sweepHours = 24))
        }
        val facts = history.runnerAttempts().due
        assertEquals(3, facts.consecutiveErrors)
        assertEquals(24, facts.newest?.sweepHours)
        assertEquals(true, facts.newest?.trouble)
        assertEquals("toadie: refused", facts.newest?.note)
    }

    @Test
    fun `the loop's settings are the newest due attempt that recorded them, which an older or manual run cannot reset`() {
        assertEquals(null to null, history.runnerAttempts().let { it.sweepHours to it.intervalSeconds })
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T07:00:00Z").copy(sweepHours = 48, intervalSeconds = 7200))
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T08:00:00Z").copy(sweepHours = 24))
        // The newest due attempts say nothing (a manual run, an older release): they leave the settings as they were.
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T09:00:00Z"))
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T09:30:00Z").copy(sweepHours = 1, intervalSeconds = 1))
        val read = history.runnerAttempts()
        assertEquals(24, read.sweepHours, "the newest due attempt that knew the sweep setting")
        assertEquals(7200, read.intervalSeconds, "the newest due attempt that knew the interval")
        assertEquals(null, read.due.newest?.sweepHours, "the newest attempt itself is as it was recorded")
    }

    @Test
    fun `a migrated store with no attempt has none of either kind`() {
        store.newestRunStart(RunKind.DUE)
        assertEquals(RunnerAttempts(AttemptFacts.NONE, AttemptFacts.NONE), history.runnerAttempts())
    }

    @Test
    fun `the runner's attempts are the newest of each kind, the errors in a row and the newest that kept a run`() {
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T06:00:00Z", exitCode = 3, note = "an old error"))
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T07:00:00Z", exitCode = 1, kept = 2 to "run-7"))
        // Newest first from here: 124 and 3 are errors, 75 too (any exit but 0 and 1), and the exit 0 before them ends the row.
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T08:00:00Z"))
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T09:00:00Z", exitCode = 124, note = "stopped"))
        store.recordAttempt(attempt(RunKind.DUE, "2026-12-08T10:00:00Z", exitCode = 3, note = "store: refused"))
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T09:30:00Z", kept = 40 to "sweep-1"))
        store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T10:30:00Z", note = "sweep skipped: the last kept sweep is 1 h old"))

        val attempts = history.runnerAttempts()
        assertEquals(attempt(RunKind.DUE, "2026-12-08T10:00:00Z", exitCode = 3, note = "store: refused"), attempts.due.newest)
        assertEquals(2, attempts.due.consecutiveErrors)
        assertEquals(attempt(RunKind.DUE, "2026-12-08T07:00:00Z", exitCode = 1, kept = 2 to "run-7"), attempts.due.newestKept)
        val skipped = attempt(RunKind.SWEEP, "2026-12-08T10:30:00Z", note = "sweep skipped: the last kept sweep is 1 h old")
        assertEquals(skipped, attempts.sweep.newest)
        assertEquals(0, attempts.sweep.consecutiveErrors)
        assertEquals(attempt(RunKind.SWEEP, "2026-12-08T09:30:00Z", kept = 40 to "sweep-1"), attempts.sweep.newestKept)
    }

    @Test
    fun `a kind that never kept a run has none, and a row of errors is read from at most a hundred attempts`() {
        repeat(AttemptFacts.ATTEMPTS_READ + 5) {
            store.recordAttempt(attempt(RunKind.SWEEP, "2026-12-08T10:00:00Z", exitCode = 3).let { first ->
                first.copy(startedAt = first.startedAt.plusSeconds(it.toLong()))
            })
        }
        val sweep = history.runnerAttempts().sweep
        assertNull(sweep.newestKept)
        assertEquals(AttemptFacts.ATTEMPTS_READ, sweep.consecutiveErrors)
        assertEquals(AttemptFacts.NONE, history.runnerAttempts().due)
    }

    @Test
    fun `an empty schema history has no schema version either, and a migrated store is at the newest`() {
        exec("CREATE TABLE flyway_schema_history (version TEXT, success BOOLEAN NOT NULL)")
        assertNull(history.schemaVersion())
        // A row without a version (a repeatable migration) is no version; a failed one does not count.
        exec("INSERT INTO flyway_schema_history VALUES ('1', true), ('1.5', true), ('3', false), (NULL, true)")
        assertEquals(1, history.schemaVersion())

        val migrated = PostgresTestSupport.newDatabase()
        PostgresStore.connect(PostgresTestSupport.storeUrl(migrated), PostgresTestSupport.PASSWORD).baselines(setOf(key(widgets)))
        val reader = PostgresHistory.connect(
            PostgresTestSupport.storeUrl(migrated),
            PostgresTestSupport.PASSWORD,
            user = PostgresTestSupport.USER,
        )
        assertEquals(6, reader.schemaVersion())
    }

    @Test
    fun `a migrated store with nothing kept has no runs`() {
        store.baselines(setOf(key(widgets)))
        assertEquals(0, history.runs(0, 10).total)
        assertEquals(emptyList(), history.runs(0, 10).items)
        assertNull(history.run(RunId("run-1")))
        assertEquals(KeptOverview(emptyList(), false), history.overview(10))
        assertEquals(KeptPairTrend(emptyList(), 0), history.pairTrend(widgets, conv, 0, 10))
    }

    @Test
    fun `runs come newest first with the total, the verdict counts and a page of the asked size`() {
        keepFourRuns()
        val all = history.runs(0, 10)
        assertEquals(4L, all.total)
        assertEquals(listOf("run-4", "run-3", "run-2", "run-1"), all.items.map { it.header.id.value })
        val newest = all.items.first()
        assertEquals(RunKind.DUE, newest.header.kind)
        assertEquals("0.16.0", newest.header.anubisVersion)
        assertEquals(t0.plus(Duration.ofHours(3)), newest.header.startedAt)
        assertEquals(t0.plus(Duration.ofHours(3)).plusMillis(9_250), newest.header.finishedAt)
        assertEquals(RunKind.SWEEP, all.items[2].header.kind)
        assertEquals(mapOf(Verdict.PASS to 1, Verdict.NOT_APPLICABLE to 1), all.items[1].verdicts)
        assertEquals(2, all.items[1].results)
        assertEquals(mapOf(Verdict.PASS to 2), all.items[3].verdicts)

        assertEquals(listOf("run-3", "run-2"), history.runs(1, 2).items.map { it.header.id.value })
        assertEquals(4L, history.runs(1, 2).total)
        assertEquals(listOf("run-1"), history.runs(3, 2).items.map { it.header.id.value })
        // Past the end: no items, the total stays.
        val past = history.runs(9, 2)
        assertEquals(emptyList(), past.items)
        assertEquals(4L, past.total)
    }

    @Test
    fun `runs that started together are ordered by id, newest id first`() {
        store.record(run("run-a", 0, result(widgets)), RunKind.DUE)
        store.record(run("run-b", 0, result(widgets)), RunKind.DUE)
        assertEquals(listOf("run-b", "run-a"), history.runs(0, 10).items.map { it.header.id.value })
    }

    @Test
    fun `a page that starts before 0 or holds nothing is refused before anything connects`() {
        val nowhere = PostgresHistory.connect(StoreUrl.parse("jdbc:postgresql://127.0.0.1:1/anubis"), "unused")
        assertFailsWith<IllegalArgumentException> { nowhere.runs(-1, 10) }
        assertFailsWith<IllegalArgumentException> { nowhere.runs(0, 0) }
        assertFailsWith<IllegalArgumentException> { nowhere.trend(1, 0) }
        assertFailsWith<IllegalArgumentException> { nowhere.overview(0) }
        assertFailsWith<IllegalArgumentException> { nowhere.pairTrend(widgets, conv, -1, 10) }
        assertFailsWith<IllegalArgumentException> { nowhere.pairTrend(widgets, conv, 0, 0) }
    }

    @Test
    fun `a run lists its results in the order they were kept, each with the score it had last time`() {
        val previous = keepFourRuns()
        val first = assertNotNull(history.run(RunId("run-1")))
        assertEquals(RunKind.DUE, first.header.kind)
        assertEquals(listOf("widgets", "gadgets"), first.results.map { it.name })
        assertEquals(listOf(widgets.address, gadgets.address), first.results.map { it.repo })
        assertEquals(listOf(null, null), first.results.map { it.previousScore })
        val one = first.results.first()
        assertEquals(conv, one.pack)
        assertEquals(Verdict.PASS, one.verdict)
        assertEquals(100, one.score)
        assertNull(one.commit)
        assertEquals(2, one.thresholds)
        assertEquals(0, one.breaking)
        assertTrue(one.detailed)

        val second = assertNotNull(history.run(RunId("run-2"))).results.single()
        val lower = assertNotNull(second.score)
        assertTrue(lower < 100, "$lower")
        assertEquals(100, second.previousScore)
        assertEquals(1, second.breaking)
        assertEquals(Verdict.FAIL, second.verdict)

        // The next one is told against the lower score, and the not-applicable result has none and is skipped as the last time.
        val third = assertNotNull(history.run(RunId("run-3"))).results
        assertEquals(lower, third[0].previousScore)
        assertNull(third[1].score)
        assertEquals(Verdict.NOT_APPLICABLE, third[1].verdict)
        assertEquals(100, third[1].previousScore)
        assertEquals(100, assertNotNull(history.run(RunId("run-4"))).results.single().previousScore)

        // The very rule the 6.9 message's delta used when the run was kept.
        previous.forEachIndexed { index, kept ->
            val seen = assertNotNull(history.run(RunId("run-${index + 1}"))).results
                .mapNotNull { r -> r.previousScore?.let { (r.repo to r.pack) to it } }.toMap()
            assertEquals(kept, seen, "run-${index + 1}")
        }
    }

    @Test
    fun `a result kept by 0 point 15 has no detail but its measurements, and a commit is carried`() {
        store.record(run("run-1", 0, result(widgets).copy(commit = "0123abcd")), RunKind.DUE)
        val id = assertNotNull(history.run(RunId("run-1"))).results.single().id
        // What 0.15.0 kept: no thresholds, checks or findings.
        exec("DELETE FROM findings", "DELETE FROM checks", "DELETE FROM thresholds")

        val summary = assertNotNull(history.run(RunId("run-1"))).results.single()
        assertEquals(0, summary.thresholds)
        assertEquals(0, summary.breaking)
        assertEquals(false, summary.detailed)
        assertEquals("0123abcd", summary.commit)
        val detail = assertNotNull(history.result(id))
        assertEquals(summary, detail.result)
        assertEquals(emptyList(), detail.thresholds)
        assertEquals(emptyList(), detail.checks)
        assertEquals(listOf("count", "unjustified"), detail.measurements.map { it.name })
    }

    /** A pack of four checks: one measured (with findings), one that failed, one that does not apply, and a ratchet to judge. */
    private val detailed = pack(
        "detail.v1",
        ratchet("suppressions", "count"),
        atMost("suppressions", "unjustified", 0.0),
        atLeast("docs", "coverage", 80.0),
        atLeast("gone", "x", 1.0),
    )

    private fun detailedResult(repo: RepoRef, baselines: Baselines, findings: List<Finding>): PackResult {
        val measured = CheckOutcome(
            listOf(measurement("count", 7.0, Direction.LOWER_IS_BETTER), measurement("unjustified", 2.0)),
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
    fun `a result tells its thresholds in the pack's order, its checks with findings, and its measurements`() {
        val findings = listOf(
            Finding("src/A.kt", 3, Severity.HIGH, "an unexplained suppression"),
            Finding("src/B.kt", null, Severity.LOW, "a whole-file one"),
        )
        val accepted = Baselines.Known(mapOf(key(widgets).copy(pack = PackId("detail.v1")) to 9.0))
        store.record(run("run-1", 0, detailedResult(widgets, accepted, findings)), RunKind.DUE)
        val id = assertNotNull(history.run(RunId("run-1"))).results.single().id
        val detail = assertNotNull(history.result(id))

        assertEquals(id, detail.result.id)
        assertEquals(PackId("detail.v1"), detail.result.pack)
        assertEquals(4, detail.result.thresholds)
        assertEquals(listOf(0, 1, 2, 3), detail.thresholds.map { it.ordinal })
        val ratchetRow = detail.thresholds[0]
        assertEquals(CheckId("suppressions"), ratchetRow.check)
        assertEquals("count", ratchetRow.measurement)
        assertEquals(Bound.Kind.RATCHET, ratchetRow.kind)
        assertEquals(9.0, ratchetRow.limit)
        assertEquals(7.0, ratchetRow.value)
        assertEquals(2.0, ratchetRow.margin)
        assertEquals(ThresholdOutcome.HOLDS, ratchetRow.outcome)
        assertNull(ratchetRow.reason)
        val atMost = detail.thresholds[1]
        assertEquals(Bound.Kind.AT_MOST, atMost.kind)
        assertEquals(ThresholdOutcome.BREAKS, atMost.outcome)
        assertEquals(-2.0, atMost.margin)
        assertEquals(1, detail.result.breaking)
        assertEquals(ThresholdOutcome.UNMEASURED, detail.thresholds[2].outcome)
        assertNull(detail.thresholds[2].value)
        assertEquals(listOf(ThresholdOutcome.NOT_APPLICABLE to "no Kotlin"), detail.thresholds.drop(3).map { it.outcome to it.reason })

        assertEquals(listOf("docs", "gone", "suppressions"), detail.checks.map { it.id.value })
        val (docs, gone, suppressions) = detail.checks
        assertEquals(5L, docs.durationMs)
        assertEquals("no source", docs.error)
        assertNull(docs.provenance)
        assertEquals(emptyList(), docs.findings)
        assertNull(gone.durationMs)
        assertEquals("no Kotlin", gone.notApplicable)
        assertEquals(0, gone.findingCount)
        assertEquals(12L, suppressions.durationMs)
        assertNull(suppressions.error)
        assertEquals(Provenance("suppressions-scan", "1.2"), suppressions.provenance)
        assertEquals(2, suppressions.findingCount)
        assertEquals(findings, suppressions.findings)

        assertEquals(
            listOf(
                KeptMeasurement(
                    CheckId("suppressions"), "count", 7.0, "count", Direction.LOWER_IS_BETTER, 9.0, Provenance("suppressions-scan", "1.2"),
                ),
                KeptMeasurement(
                    CheckId("suppressions"), "unjustified", 2.0, "count", Direction.HIGHER_IS_BETTER, null,
                    Provenance("suppressions-scan", "1.2"),
                ),
            ),
            detail.measurements,
        )
    }

    @Test
    fun `a ratchet without a baseline has no limit, and a half-kept provenance is none`() {
        store.record(run("run-1", 0, detailedResult(widgets, Baselines.NONE, emptyList())), RunKind.DUE)
        val id = assertNotNull(history.run(RunId("run-1"))).results.single().id
        exec("UPDATE checks SET provenance_version = NULL WHERE check_id = 'suppressions'")
        val detail = assertNotNull(history.result(id))
        assertNull(detail.thresholds.first().limit)
        assertNull(detail.thresholds.first().margin)
        assertNull(detail.checks.first { it.id.value == "suppressions" }.provenance)
        exec("UPDATE measurements SET provenance_source = NULL WHERE name = 'count'")
        assertNull(assertNotNull(history.result(id)).measurements.first().provenance)
    }

    @Test
    fun `an unknown run, result or trend is null or empty, not an error`() {
        keepFourRuns()
        assertNull(history.run(RunId("run-9")))
        assertNull(history.result(9_999))
        assertEquals(emptyList(), history.trend(9_999, 5))
    }

    @Test
    fun `a trend is the repo's and pack's results up to the one asked, oldest first, with their measurements`() {
        keepFourRuns()
        val widgetsIds = listOf("run-1", "run-2", "run-3").map { run ->
            assertNotNull(history.run(RunId(run))).results.first { it.name == "widgets" }.id
        }

        val whole = history.trend(widgetsIds.last(), 20)
        assertEquals(widgetsIds, whole.map { it.resultId })
        assertEquals(listOf("run-1", "run-2", "run-3"), whole.map { it.runId.value })
        assertEquals(listOf(0L, 1L, 2L).map { t0.plus(Duration.ofHours(it)).plusMillis(9_250) }, whole.map { it.at })
        assertEquals(listOf(Verdict.PASS, Verdict.FAIL, Verdict.PASS), whole.map { it.verdict })
        assertEquals(listOf(100, 50, 100), whole.map { it.score })
        assertEquals(listOf("count", "unjustified"), whole.first().measurements.map { it.name })
        assertEquals(listOf(5.0, 5.0, 5.0), whole.map { it.measurements.first().value })

        // The limit keeps the newest ones; an earlier result ends the trend there, whatever came after it.
        assertEquals(widgetsIds.takeLast(2), history.trend(widgetsIds.last(), 2).map { it.resultId })
        assertEquals(widgetsIds.take(2), history.trend(widgetsIds[1], 20).map { it.resultId })
        assertEquals(widgetsIds.take(1), history.trend(widgetsIds[0], 20).map { it.resultId })

        // Gadgets: its own two scored results and a not-applicable one, without the widgets' or a score where there is none.
        val gadgetsRun3 = assertNotNull(history.run(RunId("run-3"))).results.first { it.name == "gadgets" }
        val gadgetsTrend = history.trend(gadgetsRun3.id, 20)
        assertEquals(listOf(100, null), gadgetsTrend.map { it.score })
        assertEquals(listOf(2, 0), gadgetsTrend.map { it.measurements.size })
    }

    private fun finished(hoursAfter: Long) = t0.plus(Duration.ofHours(hoursAfter)).plusMillis(9_250)

    @Test
    fun `the overview is the newest result of every pair by address, from whichever run kept it, with its last score`() {
        keepFourRuns()
        val overview = history.overview(10)

        assertEquals(false, overview.truncated)
        assertEquals(listOf(gadgets.address, widgets.address), overview.items.map { it.result.repo })
        assertEquals(listOf("gadgets", "widgets"), overview.items.map { it.result.name })
        assertEquals(listOf("run-4", "run-3"), overview.items.map { it.runId.value })
        assertEquals(listOf(finished(3), finished(2)), overview.items.map { it.at })
        assertEquals(listOf(conv, conv), overview.items.map { it.result.pack })
        // Each is the very summary the run's own page gives for that result, so its previousScore is lastScore: the score-less
        // run-3 of gadgets is skipped (run-1's 100), and widgets' is run-2's lower one.
        val gadgetsLatest = assertNotNull(history.run(RunId("run-4"))).results.single()
        val widgetsLatest = assertNotNull(history.run(RunId("run-3"))).results.first { it.name == "widgets" }
        assertEquals(listOf(gadgetsLatest, widgetsLatest), overview.items.map { it.result })
        assertEquals(100, overview.items[0].result.previousScore)
        val lower = assertNotNull(history.run(RunId("run-2"))).results.single().score
        assertEquals(lower, overview.items[1].result.previousScore)
        assertEquals(2, overview.items[0].result.thresholds)
    }

    @Test
    fun `a result whose run was pruned between two statements is left out of the overview and the trends, never a failure`() {
        keepFourRuns()
        val widgetsNewest = assertNotNull(history.run(RunId("run-3"))).results.first { it.name == "widgets" }.id
        // What a reader sees when a prune commits between its two statements: the result rows are still in its first snapshot, the run is
        // gone from its second. Constructed here by deleting the run row under the foreign keys that would forbid it.
        exec(
            "ALTER TABLE results DROP CONSTRAINT results_run_id_fkey",
            "ALTER TABLE baselines DROP CONSTRAINT baselines_run_id_fkey",
            "DELETE FROM runs WHERE run_id = 'run-3'",
        )

        assertEquals(listOf(gadgets.address), history.overview(10).items.map { it.result.repo })
        val pair = history.pairTrend(widgets, conv, 0, 10)
        assertEquals(listOf("run-2", "run-1"), pair.items.map { it.runId.value })
        assertEquals(3, pair.total)
        assertEquals(listOf("run-1", "run-2"), history.trend(widgetsNewest, 20).map { it.runId.value })
    }

    @Test
    fun `the overview holds at most the limit and says when more pairs are kept`() {
        keepFourRuns()
        val one = history.overview(1)
        assertEquals(listOf(gadgets.address), one.items.map { it.result.repo })
        assertEquals(true, one.truncated)
        val two = history.overview(2)
        assertEquals(2, two.items.size)
        assertEquals(false, two.truncated)
        assertEquals(false, history.overview(3).truncated)
    }

    @Test
    fun `a pair's newest result without a score is the overview's, with the score it had last time, and every pack is a pair`() {
        store.record(run("run-1", 0, result(gadgets)), RunKind.DUE)
        store.record(run("run-2", 1, notApplicable(gadgets), result(widgets)), RunKind.DUE)
        val other = pack("other.v1", atMost("suppressions", "count", 9.0))
        val otherResult = Evaluator.evaluate(
            gadgets,
            other,
            listOf(CheckResult(CheckId("suppressions"), CheckOutcome(listOf(measurement("count", 5.0))), 3)),
        )
        store.record(run("run-3", 2, otherResult), RunKind.SWEEP)

        val items = history.overview(10).items
        assertEquals(
            listOf(gadgets.address to "conv.v1", gadgets.address to "other.v1", widgets.address to "conv.v1"),
            items.map { it.result.repo to it.result.pack.value },
        )
        val latest = items[0]
        assertEquals("run-2", latest.runId.value)
        assertEquals(Verdict.NOT_APPLICABLE, latest.result.verdict)
        assertNull(latest.result.score)
        assertEquals(100, latest.result.previousScore)
        assertEquals("run-3", items[1].runId.value)
        assertNull(items[1].result.previousScore)
    }

    @Test
    fun `a pair's trend is its results newest first, paged, with the total`() {
        keepFourRuns()
        val widgetsIds = listOf("run-1", "run-2", "run-3").map { run ->
            assertNotNull(history.run(RunId(run))).results.first { it.name == "widgets" }.id
        }
        val whole = history.pairTrend(widgets, conv, 0, 10)
        assertEquals(3L, whole.total)
        assertEquals(widgetsIds.reversed(), whole.items.map { it.resultId })
        assertEquals(listOf("run-3", "run-2", "run-1"), whole.items.map { it.runId.value })
        assertEquals(listOf(finished(2), finished(1), finished(0)), whole.items.map { it.at })
        assertEquals(listOf(Verdict.PASS, Verdict.FAIL, Verdict.PASS), whole.items.map { it.verdict })
        assertEquals(listOf(100, 50, 100), whole.items.map { it.score })
        assertEquals(listOf(null, null, null), whole.items.map { it.commit })

        val middle = history.pairTrend(widgets, conv, 1, 1)
        assertEquals(listOf("run-2"), middle.items.map { it.runId.value })
        assertEquals(3L, middle.total)
        val past = history.pairTrend(widgets, conv, 5, 10)
        assertEquals(emptyList(), past.items)
        assertEquals(3L, past.total)

        // Gadgets keeps its score-less point, and a commit is carried.
        val gadgetsTrend = history.pairTrend(gadgets, conv, 0, 10)
        assertEquals(listOf(100, null, 100), gadgetsTrend.items.map { it.score })
        assertEquals(listOf("run-4", "run-3", "run-1"), gadgetsTrend.items.map { it.runId.value })
        assertEquals(Verdict.NOT_APPLICABLE, gadgetsTrend.items[1].verdict)

        assertEquals(KeptPairTrend(emptyList(), 0), history.pairTrend(RepoRef.of("https://github.com/acme/none"), conv, 0, 10))
        assertEquals(KeptPairTrend(emptyList(), 0), history.pairTrend(widgets, PackId("other.v1"), 0, 10))
    }

    @Test
    fun `a pair's trend carries the commit its result was measured at`() {
        store.record(run("run-1", 0, result(widgets).copy(commit = "0123abcd")), RunKind.DUE)
        assertEquals(listOf("0123abcd"), history.pairTrend(widgets, conv, 0, 10).items.map { it.commit })
    }

    @Test
    fun `a store that cannot be reached is a StoreException that names the store and not the password`() {
        val dead = PostgresHistory.connect(StoreUrl.parse("jdbc:postgresql://localhost:1/anubis"), "hunter2")
        val error = assertFailsWith<StoreException> { dead.runs(0, 10) }
        val prefix = "the store at jdbc:postgresql://localhost:1/anubis could not read the runs: "
        assertTrue(error.message.orEmpty().startsWith(prefix), error.message)
        assertTrue("hunter2" !in error.message.orEmpty())
        assertFailsWith<StoreException> { dead.schemaVersion() }
        assertFailsWith<StoreException> { dead.run(RunId("run-1")) }
        assertFailsWith<StoreException> { dead.result(1) }
        assertFailsWith<StoreException> { dead.trend(1, 1) }
        assertFailsWith<StoreException> { dead.overview(1) }
        assertFailsWith<StoreException> { dead.pairTrend(widgets, conv, 0, 1) }
        assertFailsWith<StoreException> { dead.adoptions() }
        assertFailsWith<StoreException> { dead.runnerAttempts() }
        val wrong = PostgresHistory.connect(url, "not-the-password-1", user = PostgresTestSupport.USER)
        val refused = assertFailsWith<StoreException> { wrong.runs(0, 10) }
        assertTrue("not-the-password-1" !in refused.message.orEmpty() && PostgresTestSupport.PASSWORD !in refused.message.orEmpty())
    }

    @Test
    fun `a read-only transaction refuses a write that the owner could make, and a plain one keeps it`() {
        keepFourRuns()
        val calls = StoreCalls(url, PostgresTestSupport.USER, PostgresTestSupport.PASSWORD, StoreTimeouts.DEFAULT)
        val refused = assertFailsWith<StoreException> { calls.call("delete", "", readOnly = true) { exec("DELETE FROM measurements") } }
        assertTrue("read-only transaction" in refused.message.orEmpty(), refused.message)
        assertEquals(4L, history.runs(0, 10).total)
        // The control: the same statement, not read-only, goes through (and the history's own calls never write).
        calls.call("delete", "") { exec("DELETE FROM measurements") }
        assertEquals(emptyList(), history.trend(1, 5).flatMap { it.measurements })
    }

    @Test
    fun `a read blocked on a lock ends within the call time-out`() {
        keepFourRuns()
        val impatient = PostgresHistory.connect(
            url,
            PostgresTestSupport.PASSWORD,
            StoreTimeouts(Duration.ofSeconds(5), Duration.ofSeconds(30), Duration.ofSeconds(2)),
            PostgresTestSupport.USER,
        )
        assertEquals(4L, impatient.runs(0, 10).total)
        PostgresTestSupport.connect(database).use { locker ->
            locker.autoCommit = false
            locker.createStatement().use { it.execute("LOCK TABLE runs IN ACCESS EXCLUSIVE MODE") }
            val error = assertFailsWith<StoreException> { impatient.runs(0, 10) }
            assertEquals("the store at $url did not read the runs within 2000 ms", error.message)
            locker.rollback()
        }
        assertEquals(4L, impatient.runs(0, 10).total)
    }
}
