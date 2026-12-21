package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiFlakeRate
import ch.nokillswit.anubis.checks.FlakeRules
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `flake-rate-v2` of `tests.v2` (DESIGN.md M2-5b): only failed tests count, a time-out is a failure, and no `ERROR` over 40 looks. */
class CiFlakeRateV2Test {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val now = Instant.parse("2026-12-07T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val ci = ".github/workflows/ci.yml"

    private fun run(id: Long, hoursAgo: Long = 24, attempt: Int = 1, conclusion: String? = "success") = CompletedRun(
        id, now.minus(Duration.ofHours(hoursAgo)), conclusion, attempt, "%07x".format(id).padEnd(40, '0'), "main", "push",
    )

    private fun clean(count: Int) = (0 until count).map { run(100L + it) }

    private fun v2(github: FakeGitHub): CheckOutcome = CiFlakeRate(github, clock, FlakeRules.V2).run(CheckContext(repo))

    private fun v1(github: FakeGitHub): CheckOutcome = CiFlakeRate(github, clock).run(CheckContext(repo))

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun findings(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private fun github(
        runs: Map<String, List<CompletedRun>>,
        attempts: Map<Long, AttemptJobs> = emptyMap(),
        files: Map<String, String?> = emptyMap(),
    ) = FakeGitHub(completed = CompletedRuns(runs, attempts, files))

    private val failedThenPassed =
        AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", "Run tests"), AttemptJob(2, "build", "success", null)))

    private fun cut(job: String, minutes: Long, step: String? = "Run tests") =
        AttemptJob(1, job, "cancelled", null, Duration.ofMinutes(minutes), step)

    private fun cutThenPassed(minutes: Long, step: String? = "Run tests") =
        AttemptJobs(2, listOf(cut("images", minutes, step), AttemptJob(2, "images", "success", null)))

    private fun failedAt(vararg steps: String?) = AttemptJobs(
        steps.size + 1,
        steps.mapIndexed { n, step -> AttemptJob(1, "job$n", "failure", step) } + AttemptJob(2, "job0", "success", null),
    )

    private fun workflow(minutes: Int) = "jobs:\n  images:\n    runs-on: ubuntu-latest\n    timeout-minutes: $minutes\n"

    private fun file(id: Long) = "$ci@" + "%07x".format(id).padEnd(40, '0')

    private val v1Measures = listOf("flake_pct", "flaky_runs", "passed_on_rerun", "passed_on_later_run", "failed_runs", "runs_considered")

    @Test
    fun `it is a check of its own, with the measurements of flake-rate and five more`() {
        val check = CiFlakeRate(FakeGitHub(), clock, FlakeRules.V2)
        assertEquals("flake-rate-v2", check.id.toString())
        assertEquals(CiFlakeRate.ID_V2, check.id)
        assertEquals("flake-rate", CiFlakeRate.ID.toString())
        assertEquals(v1Measures.toSet(), CiFlakeRate(FakeGitHub(), clock).measures)
        val outcome = v2(github(mapOf("ci.yml" to clean(20))))
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals(
            v1Measures + listOf("flaky_elsewhere", "passed_after_timeout", "timeouts_unread", "runs_unlooked", "window_days"),
            outcome.measurements.map { it.name },
        )
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 20.0, 0.0, 0.0, 0.0, 0.0, 30.0), outcome.measurements.map { it.value })
        assertEquals("days", outcome.measurements.last().unit)
        assertEquals(Direction.HIGHER_IS_BETTER, outcome.measurements.last().direction)
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `where every failure is a test's, nothing is a time-out and nothing is left unlooked it measures what flake-rate measures`() {
        val runs = mapOf("ci.yml" to clean(19) + run(7, attempt = 2), "e2e.yml" to listOf(run(2, 5, conclusion = "failure")))
        val one = v1(github(runs, mapOf(7L to failedThenPassed)))
        val two = v2(github(runs, mapOf(7L to failedThenPassed)))
        assertEquals(one.measurements, two.measurements.take(one.measurements.size))
        assertEquals(one.findings, two.findings)
        assertEquals(one.error, two.error)
    }

    @Test
    fun `a run that passed on a re-run after a job was cut by its time-out is flaky, and flake-rate does not see it`() {
        val runs = mapOf("ci.yml" to clean(19) + run(7, attempt = 2))
        val answers = github(runs, mapOf(7L to cutThenPassed(35)), mapOf(file(7) to workflow(30)))
        val outcome = v2(answers)
        assertEquals(5.0, measured(outcome)["flake_pct"])
        assertEquals(1.0, measured(outcome)["passed_on_rerun"])
        assertEquals(1.0, measured(outcome)["passed_after_timeout"])
        assertEquals(0.0, measured(outcome)["timeouts_unread"])
        val message = "$ci: run 7 (0000007) passed on attempt 2; failed before: images (Run tests, timed out after 35 min)"
        assertEquals(listOf(message), findings(outcome))
        assertEquals(Severity.MEDIUM, outcome.findings.single().severity)
        assertEquals(listOf("attempts 7", "file ${file(7)}"), answers.asked.takeLast(2))
        val old = github(runs, mapOf(7L to cutThenPassed(35)), mapOf(file(7) to workflow(30)))
        assertEquals(0.0, measured(v1(old))["flake_pct"])
        assertEquals(emptyList(), v1(old).findings)
        assertTrue(old.asked.none { it.startsWith("file") })
    }

    @Test
    fun `a cancellation that stopped before the limit is no time-out, and a job that failed is named without a read of the workflow`() {
        val runs = mapOf("ci.yml" to clean(18) + run(7, attempt = 2) + run(8, attempt = 2))
        val answers = github(
            runs,
            mapOf(7L to cutThenPassed(5), 8L to failedThenPassed),
            mapOf(file(7) to workflow(30), file(8) to workflow(30)),
        )
        val outcome = v2(answers)
        assertEquals(1.0, measured(outcome)["flaky_runs"])
        assertEquals(0.0, measured(outcome)["passed_after_timeout"])
        assertEquals(listOf("$ci: run 8 (0000008) passed on attempt 2; failed before: build (Run tests)"), findings(outcome))
        assertEquals(1, answers.asked.count { it.startsWith("file") })
    }

    @Test
    fun `a time-out that cannot be read is said so and left as flake-rate reads it, not flaky`() {
        val runs = mapOf("ci.yml" to clean(19) + run(7, attempt = 2))
        val outcome = v2(github(runs, mapOf(7L to cutThenPassed(35)), mapOf(file(7) to null)))
        assertEquals(0.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["timeouts_unread"])
        assertEquals(
            listOf(
                "$ci: run 7: 1 job(s) were cancelled after they ran, and whether a time-out cut them cannot " +
                    "be read (images: $ci is not in the repo at 0000007); they are not counted as time-outs",
            ),
            findings(outcome),
        )
        assertEquals(Severity.LOW, outcome.findings.single().severity)
    }

    @Test
    fun `an unread time-out beside a cut one is a note on a run that is flaky all the same`() {
        val jobs = AttemptJobs(
            3,
            listOf(
                cut("images", 40),
                cut("ghost", 40),
                AttemptJob(2, "build", "success", null),
            ),
        )
        val outcome = v2(github(mapOf("ci.yml" to clean(19) + run(7, attempt = 3)), mapOf(7L to jobs), mapOf(file(7) to workflow(30))))
        assertEquals(1.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["passed_after_timeout"])
        assertEquals(1.0, measured(outcome)["timeouts_unread"])
        assertEquals(
            listOf(
                "$ci: run 7 (0000007) passed on attempt 3; failed before: images (Run tests, timed out after 40 min)",
                "$ci: run 7: 1 job(s) were cancelled after they ran, and whether a time-out cut them cannot " +
                    "be read (ghost: no job of $ci has that name (a name made only of expressions cannot be matched)); " +
                    "they are not counted as time-outs",
            ),
            findings(outcome),
        )
    }

    @Test
    fun `a run that broke only at steps that run no tests is flaky elsewhere, not in the rate, and the finding names the step`() {
        val runs = mapOf("ci.yml" to clean(17) + run(7, attempt = 2) + run(8, attempt = 2) + run(9, attempt = 2))
        val attempts = mapOf(7L to failedAt("Build images"), 8L to failedAt("Scan the images", "Run E2E"), 9L to failedAt(null))
        val outcome = v2(github(runs, attempts))
        assertEquals(5.0, measured(outcome)["flake_pct"])
        assertEquals(1.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["passed_on_rerun"])
        assertEquals(2.0, measured(outcome)["flaky_elsewhere"])
        val left = "no step that runs tests is known to have failed: not in flake_pct"
        assertEquals(
            listOf(
                "$ci: run 8 (0000008) passed on attempt 2; failed before: job0 (Scan the images), job1 (Run E2E)",
                "$ci: run 7 (0000007) passed on attempt 2; failed before: job0 (Build images); $left",
                "$ci: run 9 (0000009) passed on attempt 2; failed before: job0; $left",
            ),
            findings(outcome),
        )
        assertEquals(listOf(Severity.MEDIUM, Severity.LOW, Severity.LOW), outcome.findings.map { it.severity })
        assertEquals(15.0, measured(v1(github(runs, attempts)))["flake_pct"])
    }

    @Test
    fun `a failed run that passed on a later run is looked into too, every attempt of it`() {
        fun nightly(id: Long, of: Long, hoursAgo: Long, conclusion: String, attempt: Int = 1) =
            run(id, hoursAgo, attempt, conclusion).copy(headSha = run(of).headSha)
        val runs = mapOf(
            "ci.yml" to clean(14),
            "e2e.yml" to listOf(
                nightly(1, 1, 70, "failure"), nightly(2, 1, 60, "failure", attempt = 2), nightly(3, 1, 50, "success"),
                nightly(4, 4, 40, "failure"), nightly(5, 4, 30, "success"), nightly(6, 6, 20, "failure"),
            ),
        )
        val twice = AttemptJobs(2, listOf(AttemptJob(1, "e2e", "failure", "Run E2E"), AttemptJob(2, "e2e", "failure", "Build images")))
        val none = AttemptJobs(0, emptyList())
        val once = AttemptJobs(1, listOf(AttemptJob(1, "e2e", "failure", "Build images")))
        val answers = github(runs, mapOf(1L to once, 2L to twice, 4L to none))
        val outcome = v2(answers)
        assertEquals(5.0, measured(outcome)["flake_pct"])
        assertEquals(0.0, measured(outcome)["passed_on_rerun"])
        assertEquals(1.0, measured(outcome)["passed_on_later_run"])
        assertEquals(2.0, measured(outcome)["flaky_elsewhere"])
        assertEquals(4.0, measured(outcome)["failed_runs"])
        // Run 6 failed and never passed: a failure to act on, not a flake, and not looked into.
        assertEquals(setOf("attempts 1", "attempts 2", "attempts 4"), answers.asked.filter { it.startsWith("attempts") }.toSet())
        val e2e = ".github/workflows/e2e.yml"
        val left = "no step that runs tests is known to have failed: not in flake_pct"
        assertEquals(
            listOf(
                "$e2e: run 2 (0000001) failed; run 3 passed later on the same commit; failed before: e2e (Run E2E), e2e (Build images)",
                "$e2e: run 1 (0000001) failed; run 3 passed later on the same commit; failed before: e2e (Build images); $left",
                "$e2e: run 4 (0000004) failed; run 5 passed later on the same commit; failed before: no job is listed; $left",
            ),
            findings(outcome),
        )
    }

    @Test
    fun `a time-out counts by the step it cut, and is read beside a failure that is no test's`() {
        val runs = mapOf("ci.yml" to clean(17) + run(7, attempt = 2) + run(8, attempt = 2) + run(9, attempt = 2))
        val beside = AttemptJobs(2, listOf(AttemptJob(1, "scan", "failure", "Scan the images"), cut("images", 31)))
        val outcome = v2(
            github(
                runs,
                mapOf(7L to cutThenPassed(35, "Build images"), 8L to beside, 9L to cutThenPassed(35, step = null)),
                listOf(7L, 8L, 9L).associate { file(it) to workflow(30) },
            ),
        )
        assertEquals(1.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["passed_after_timeout"])
        assertEquals(2.0, measured(outcome)["flaky_elsewhere"])
        val left = "no step that runs tests is known to have failed: not in flake_pct"
        assertEquals(
            listOf(
                "$ci: run 8 (0000008) passed on attempt 2; " +
                    "failed before: scan (Scan the images), images (Run tests, timed out after 31 min)",
                "$ci: run 7 (0000007) passed on attempt 2; failed before: images (Build images, timed out after 35 min); $left",
                "$ci: run 9 (0000009) passed on attempt 2; failed before: images (timed out after 35 min); $left",
            ),
            findings(outcome),
        )
    }

    @Test
    fun `a page that does not hold every job says so, unless a failed test was among those read`() {
        val runs = mapOf("ci.yml" to clean(18) + run(7, attempt = 2) + run(8, attempt = 2))
        val outcome = v2(github(runs, mapOf(7L to AttemptJobs(120, emptyList()), 8L to failedThenPassed.copy(total = 120))))
        assertEquals(1.0, measured(outcome)["flaky_runs"])
        assertEquals(0.0, measured(outcome)["flaky_elsewhere"])
        assertEquals(
            listOf(
                "$ci: run 8 (0000008) passed on attempt 2; failed before: build (Run tests)",
                "$ci: run 7: 0 of the 120 jobs of its attempts were read and no test failed in them; it is not in flake_pct",
            ),
            findings(outcome),
        )
    }

    @Test
    fun `failed runs that passed later share the forty looks with the re-runs`() {
        val failed = (1..30).map { run(it.toLong(), hoursAgo = 12L * it + 1, conclusion = "failure") }
        val later = failed.map { it.copy(id = it.id + 1000, createdAt = it.createdAt.plusSeconds(60), conclusion = "success") }
        val reruns = (31..45).map { run(it.toLong(), hoursAgo = 12L * it, attempt = 2) }
        val answers = github(mapOf("ci.yml" to failed + later + reruns), (1L..45L).associateWith { failedThenPassed })
        val outcome = v2(answers)
        assertEquals(40, answers.asked.count { it.startsWith("attempts") })
        assertEquals(5.0, measured(outcome)["runs_unlooked"])
        assertEquals(70.0, measured(outcome)["runs_considered"])
        assertEquals(30.0, measured(outcome)["passed_on_later_run"])
        assertEquals(10.0, measured(outcome)["passed_on_rerun"])
    }

    /**
     * Runs 1 to [reruns] passed on a re-run, run n [hoursOf]`(n)` hours ago, alternating ci.yml and e2e.yml; twenty clean runs a day
     * ago and [older] clean runs 25 days ago.
     */
    private fun many(reruns: Int, older: Int = 10, hoursOf: (Int) -> Long = { 12L * it }): FakeGitHub {
        val listed = (1..reruns).map { run(it.toLong(), hoursAgo = hoursOf(it), attempt = 2) }
        val oldClean = (0 until older).map { run(500L + it, hoursAgo = 24L * 25) }
        val byWorkflow = mapOf(
            "ci.yml" to listed.filter { it.id % 2 == 1L } + clean(20) + oldClean,
            "e2e.yml" to listed.filter { it.id % 2 == 0L },
        )
        return github(byWorkflow, (1L..reruns).associateWith { failedThenPassed })
    }

    @Test
    fun `more re-runs than the check looks into are no error, the newest forty are looked into and the rate reads from the oldest`() {
        val answers = many(45)
        val outcome = v2(answers)
        assertNull(outcome.error)
        assertEquals(40, answers.asked.count { it.startsWith("attempts") })
        assertEquals((1L..40L).map { "attempts $it" }.toSet(), answers.asked.filter { it.startsWith("attempts") }.toSet())
        // The 40 re-runs and the 20 clean runs of a day ago: the five older re-runs and the ten clean runs of 25 days ago are out.
        assertEquals(60.0, measured(outcome)["runs_considered"])
        assertEquals(40.0, measured(outcome)["flaky_runs"])
        assertEquals(4000.0 / 60, measured(outcome)["flake_pct"])
        assertEquals(5.0, measured(outcome)["runs_unlooked"])
        assertEquals(20.0, measured(outcome)["window_days"])
        val note = ".github/workflows: 5 run(s) that passed on a re-run or a later run, older than the newest 40, were not looked into: " +
            "flake_pct reads the runs of the last 20 day(s) only"
        assertEquals(note, findings(outcome).first())
        assertEquals(Severity.LOW, outcome.findings.first().severity)
        assertEquals(41, outcome.findings.size)
    }

    @Test
    fun `flake-rate stays an error over forty re-runs, and forty is no limit to v2`() {
        assertEquals(
            "45 runs on main passed on a re-run in the last 30 days, over the 40 the check looks into",
            v1(many(45)).error,
        )
        val limit = many(40)
        val outcome = v2(limit)
        assertEquals(0.0, measured(outcome)["runs_unlooked"])
        assertEquals(30.0, measured(outcome)["window_days"])
        assertEquals(70.0, measured(outcome)["runs_considered"])
        assertTrue(outcome.findings.none { it.severity == Severity.LOW }, findings(outcome).toString())
    }

    @Test
    fun `a cut that leaves under seven days leaves the rate out and says why, the other measurements stay`() {
        // 45 re-runs an hour apart: the newest 40 reach back 40 hours, and the 12 flakes of the days before are out of reach.
        val outcome = v2(many(45, hoursOf = { it.toLong() }))
        assertNull(outcome.error)
        assertNull(measured(outcome)["flake_pct"])
        assertEquals(1.7, measured(outcome)["window_days"])
        assertEquals(5.0, measured(outcome)["runs_unlooked"])
        assertEquals(40.0, measured(outcome)["flaky_runs"])
        assertEquals(
            listOf(
                ".github/workflows: the 45 runs that passed on a re-run or a later run in the last 30 days, of which the " +
                    "newest 40 were looked into, reach back 1.7 day(s) only, under the 7 a rate needs: flake_pct is not measured",
                ".github/workflows: 5 run(s) that passed on a re-run or a later run, older than the newest 40, were not looked into: " +
                    "flake_pct reads the runs of the last 1.7 day(s) only",
            ),
            findings(outcome).take(2),
        )
    }

    @Test
    fun `a reach under a day is a fraction, and seven days is enough while 6,9 is not`() {
        val quick = v2(many(45, hoursOf = { it / 4L }))
        assertEquals(0.4, measured(quick)["window_days"])
        assertTrue("reach back 0.4 day(s) only" in findings(quick)[0], findings(quick)[0])
        val seven = v2(many(45, hoursOf = { if (it <= 39) it.toLong() else 168L + it - 40 }))
        assertEquals(7.0, measured(seven)["window_days"])
        assertEquals(4000.0 / 60, measured(seven)["flake_pct"])
        val short = v2(many(45, hoursOf = { if (it <= 39) it.toLong() else 165L + it - 40 }))
        assertEquals(6.9, measured(short)["window_days"])
        assertNull(measured(short)["flake_pct"])
    }

    @Test
    fun `a listing cut short of the window is the reach of the rate, the shortest of the workflows' when none was unlooked`() {
        fun full(first: Long, hours: Int) = (0 until 100).map { run(first + it, hoursAgo = 1L + it % hours) }
        val outcome = v2(github(mapOf("ci.yml" to full(1000, 70), "e2e.yml" to full(2000, 20))))
        assertEquals(200.0, measured(outcome)["runs_considered"])
        assertEquals(0.0, measured(outcome)["runs_unlooked"])
        assertEquals(0.8, measured(outcome)["window_days"])
        assertEquals(0.0, measured(outcome)["flake_pct"])
        val cut = "the newest 100 completed runs do not reach back 30 days; the runs before them are not counted"
        assertEquals(listOf("$ci: $cut", ".github/workflows/e2e.yml: $cut"), findings(outcome))
        val alone = v2(github(mapOf("ci.yml" to full(1000, 70))))
        assertEquals(2.9, measured(alone)["window_days"])
    }

    @Test
    fun `a listing cut more recently than the oldest looked re-run is the reach of the rate, and under seven days it is no rate`() {
        val reruns = (1..45).map { run(it.toLong(), hoursAgo = 12L * it, attempt = 2) }
        val busy = (0 until 100).map { run(1000L + it, hoursAgo = 1L + it) }
        val outcome = v2(github(mapOf("ci.yml" to busy, "e2e.yml" to reruns), (1L..45L).associateWith { failedThenPassed }))
        assertEquals(4.2, measured(outcome)["window_days"])
        assertNull(measured(outcome)["flake_pct"])
        assertTrue(findings(outcome)[0].endsWith("reach back 4.2 day(s) only, under the 7 a rate needs: flake_pct is not measured"))
    }

    @Test
    fun `the note of a cut listing survives the cut of the re-runs`() {
        val reruns = (1..45).map { run(it.toLong(), hoursAgo = 12L * it, attempt = 2) }
        val listing = reruns + (0 until 55).map { run(500L + it, hoursAgo = 600L + it) }
        val outcome = v2(github(mapOf("ci.yml" to listing), (1L..45L).associateWith { failedThenPassed }))
        assertEquals(20.0, measured(outcome)["window_days"])
        assertEquals(40.0, measured(outcome)["runs_considered"])
        val cut = "$ci: the newest 100 completed runs do not reach back 30 days; the runs before them are not counted"
        assertTrue(cut in findings(outcome), findings(outcome).toString())
    }

    @Test
    fun `two re-runs at the same moment in two workflows are cut by id, the lower one is the unlooked`() {
        val inCi = (1..39).filter { it % 2 == 1 } + 40
        val inE2e = (1..39).filter { it % 2 == 0 } + 41
        fun listed(ids: List<Int>) = ids.map { run(it.toLong(), hoursAgo = 12L * minOf(it, 40), attempt = 2) }
        val answers = github(
            mapOf("ci.yml" to listed(inCi) + clean(20), "e2e.yml" to listed(inE2e)),
            (1L..41L).associateWith { failedThenPassed },
        )
        val outcome = v2(answers)
        assertEquals(1.0, measured(outcome)["runs_unlooked"])
        assertEquals(60.0, measured(outcome)["runs_considered"])
        assertEquals(20.0, measured(outcome)["window_days"])
        assertEquals(40, answers.asked.count { it.startsWith("attempts") })
        assertTrue("attempts 41" in answers.asked && "attempts 40" !in answers.asked)
    }

    @Test
    fun `the reads of workflow files go to the newest runs first, so the oldest are the ones left unread`() {
        // 40 runs that passed on a re-run, each after a job cancelled at 35 minutes: a workflow that calls a reusable one is two
        // reads a commit, so the 60 reads cover the newest 30 runs, and the 10 oldest stay unread.
        val workflow = "jobs:\n  images:\n    timeout-minutes: 30\n  call:\n    uses: ./.github/workflows/reuse.yml\n"
        val reuse = "on: workflow_call\njobs:\n  inner:\n    timeout-minutes: 20\n"
        val runs = (1..40).map { run(it.toLong(), hoursAgo = 12L * it, attempt = 2) }
        val files = runs.flatMap { listOf("$ci@${it.headSha}" to workflow, ".github/workflows/reuse.yml@${it.headSha}" to reuse) }.toMap()
        val answers = github(mapOf("ci.yml" to runs), (1L..40L).associateWith { cutThenPassed(35) }, files)
        val outcome = v2(answers)
        assertNull(outcome.error)
        assertEquals(60, answers.asked.count { it.startsWith("file") })
        assertEquals(30.0, measured(outcome)["passed_after_timeout"])
        assertEquals(30.0 * 100 / 40, measured(outcome)["flake_pct"])
        assertEquals(10.0, measured(outcome)["timeouts_unread"])
        val notes = findings(outcome).filter { "cannot be read" in it }
        assertEquals((31..40).map { "$ci: run $it:" }.toSet(), notes.map { it.substringBefore(" 1 job(s)") }.toSet())
        assertTrue(findings(outcome).none { "run 30:" in it })
    }
}
