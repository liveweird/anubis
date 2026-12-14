package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiFlakeRate
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CiFlakeRateTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val now = Instant.parse("2026-12-07T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val ci = ".github/workflows/ci.yml"
    private val provenance = Provenance("github-actions-api", "2022-11-28")

    /**
     * Run [id], created [daysAgo] days before now, on a commit of its own unless [sha] names one. The default sha is the id in seven
     * hexadecimal digits, so no two ids share a commit (`"c$id"` padded with zeros would make runs 1, 10 and 100 one commit).
     */
    private fun run(id: Long, daysAgo: Long = 1, conclusion: String? = "success", attempt: Int = 1, sha: String = "%07x".format(id)) =
        CompletedRun(id, now.minus(Duration.ofDays(daysAgo)), conclusion, attempt, sha.padEnd(40, '0'), "main", "push")

    /** [count] runs that simply passed, a day ago, ids from 100. */
    private fun clean(count: Int) = (0 until count).map { run(100L + it) }

    private val failedThenPassed =
        AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", "Run tests"), AttemptJob(2, "build", "success", null)))

    private fun check(github: FakeGitHub, at: RepoRef = repo): CheckOutcome = CiFlakeRate(github, clock).run(CheckContext(at))

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private fun findings(outcome: CheckOutcome): List<String> = outcome.findings.map { it.toString() }

    private fun ciOnly(runs: List<CompletedRun>, attempts: Map<Long, AttemptJobs> = emptyMap()) =
        FakeGitHub(completed = CompletedRuns(mapOf("ci.yml" to runs), attempts))

    private fun notMeasuredNote(listed: String, counted: Int) =
        ".github/workflows: $counted run(s) of $listed on main in the last 30 days ended in success or failure; " +
            "a rate needs 20: flake_pct is not measured"

    @Test
    fun `a repo that is not on github is an error, and nothing is asked`() {
        val github = FakeGitHub()
        val outcome = check(github, RepoRef.of("/src/abc"))
        assertEquals("/src/abc is not a github.com repository", outcome.error)
        assertNull(outcome.provenance)
        assertEquals(emptyList(), github.asked)
    }

    @Test
    fun `a repo with none of the three workflows is an error`() {
        val github = FakeGitHub()
        val outcome = check(github)
        assertEquals("none of ci.yml, e2e.yml, quality.yml exists on main", outcome.error)
        assertEquals(provenance, outcome.provenance)
        assertEquals(
            listOf("completed ci.yml@main limit 100", "completed e2e.yml@main limit 100", "completed quality.yml@main limit 100"),
            github.asked,
        )
    }

    @Test
    fun `twenty clean runs measure a rate of zero, every declared measurement, and no finding`() {
        val github = ciOnly(clean(20))
        val check = CiFlakeRate(github, clock)
        val outcome = check.run(CheckContext(repo))
        assertEquals(
            listOf("flake_pct", "flaky_runs", "passed_on_rerun", "passed_on_later_run", "failed_runs", "runs_considered"),
            outcome.measurements.map { it.name },
        )
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 20.0), outcome.measurements.map { it.value })
        assertEquals(listOf("pct") + List(5) { "count" }, outcome.measurements.map { it.unit })
        assertEquals(
            List(5) { Direction.LOWER_IS_BETTER } + Direction.HIGHER_IS_BETTER,
            outcome.measurements.map { it.direction },
        )
        assertEquals(check.measures, outcome.measurements.map { it.name }.toSet())
        assertEquals("flake-rate", check.id.toString())
        assertEquals(CheckKind.TOOL, check.kind)
        assertEquals(emptyList(), outcome.findings)
        assertEquals(provenance, outcome.provenance)
        assertTrue(github.asked.none { it.startsWith("attempts") })
    }

    @Test
    fun `a run that passed on a re-run after a job failed is flaky, and the finding names the job and its step`() {
        val github = ciOnly(clean(19) + run(7, attempt = 2), mapOf(7L to failedThenPassed))
        val outcome = check(github)
        assertEquals(
            mapOf(
                "flake_pct" to 5.0, "flaky_runs" to 1.0, "passed_on_rerun" to 1.0, "passed_on_later_run" to 0.0,
                "failed_runs" to 0.0, "runs_considered" to 20.0,
            ),
            measured(outcome),
        )
        assertEquals(listOf("$ci: run 7 (0000007) passed on attempt 2; failed before: build (Run tests)"), findings(outcome))
        assertEquals(Severity.MEDIUM, outcome.findings.single().severity)
        assertEquals("attempts 7", github.asked.last())
    }

    @Test
    fun `a re-run of a cancelled attempt, of a green one, or one that failed again is not flaky`() {
        val cancelled = AttemptJobs(2, listOf(AttemptJob(1, "build", "cancelled", null), AttemptJob(2, "build", "success", null)))
        val green = AttemptJobs(
            3,
            listOf(AttemptJob(1, "build", "success", null), AttemptJob(2, "build", null, null), AttemptJob(3, "build", "success", null)),
        )
        val runs = clean(17) + run(1, attempt = 2) + run(2, attempt = 3) + run(3, conclusion = "failure", attempt = 2)
        val github = ciOnly(runs, mapOf(1L to cancelled, 2L to green))
        val outcome = check(github)
        assertEquals(0.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["failed_runs"])
        assertEquals(20.0, measured(outcome)["runs_considered"])
        assertEquals(0.0, measured(outcome)["flake_pct"])
        assertEquals(emptyList(), outcome.findings)
        assertEquals(listOf("attempts 1", "attempts 2"), github.asked.filter { it.startsWith("attempts") })
    }

    private fun laterRuns(): Map<String, List<CompletedRun>> = mapOf(
        "ci.yml" to clean(17) + listOf(
            run(1, 3, "failure", sha = "aaa"), run(2, 2, sha = "aaa"),
            run(3, 5, sha = "bbb"), run(4, 4, "failure", sha = "bbb"),
            run(5, 6, "timed_out", sha = "ccc"), run(6, 6, sha = "ccc"),
            run(8, 2, "failure", sha = "ddd"), run(9, 1, "failure", sha = "ddd"),
        ),
        "e2e.yml" to listOf(run(10, 1, sha = "bbb")),
    )

    @Test
    fun `a run that failed and whose workflow passed later on the same commit is flaky, and the other way round is not`() {
        val github = FakeGitHub(completed = CompletedRuns(laterRuns()))
        val outcome = check(github)
        assertEquals(26.0, measured(outcome)["runs_considered"])
        assertEquals(2.0, measured(outcome)["flaky_runs"])
        assertEquals(2.0, measured(outcome)["passed_on_later_run"])
        assertEquals(0.0, measured(outcome)["passed_on_rerun"])
        assertEquals(5.0, measured(outcome)["failed_runs"])
        assertEquals(200.0 / 26, measured(outcome)["flake_pct"])
        assertEquals(
            listOf(
                "$ci: run 1 (aaa0000) failed; run 2 passed later on the same commit",
                "$ci: run 5 (ccc0000) failed; run 6 passed later on the same commit",
            ),
            findings(outcome),
        )
        assertTrue(github.asked.none { it.startsWith("attempts") })
    }

    @Test
    fun `only the default branch's own pushes, schedules and manual runs of the last 30 days count`() {
        val outside = listOf(
            run(1, conclusion = "failure").copy(headBranch = "feat/x"),
            run(2, conclusion = "failure").copy(headBranch = null),
            run(3, conclusion = "failure").copy(event = "pull_request"),
            run(4, daysAgo = 31, conclusion = "failure"),
        )
        val inside = listOf(run(5, daysAgo = 30), run(6).copy(event = "schedule"), run(7).copy(event = "workflow_dispatch"))
        val outcome = check(ciOnly(clean(20) + outside + inside))
        assertEquals(23.0, measured(outcome)["runs_considered"])
        assertEquals(0.0, measured(outcome)["failed_runs"])
    }

    @Test
    fun `cancelled, skipped and unfinished runs are left out of the count`() {
        val left = listOf("cancelled", "skipped", "startup_failure", "action_required", null).mapIndexed { index, conclusion ->
            run(index + 1L, conclusion = conclusion)
        }
        val outcome = check(ciOnly(clean(20) + left))
        assertEquals(20.0, measured(outcome)["runs_considered"])
        assertEquals(0.0, measured(outcome)["failed_runs"])
        assertEquals(0.0, measured(outcome)["flake_pct"])
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `fewer than twenty runs leave the rate out and say so, and the counts stay`() {
        val few = check(ciOnly(clean(18) + run(7, attempt = 2), mapOf(7L to failedThenPassed)))
        assertNull(measured(few)["flake_pct"])
        assertEquals(1.0, measured(few)["flaky_runs"])
        assertEquals(19.0, measured(few)["runs_considered"])
        assertEquals(
            listOf(
                notMeasuredNote("ci.yml", 19),
                "$ci: run 7 (0000007) passed on attempt 2; failed before: build (Run tests)",
            ),
            findings(few),
        )
        assertEquals(Severity.LOW, few.findings.first().severity)
        val none = check(FakeGitHub(completed = CompletedRuns(mapOf("ci.yml" to emptyList(), "e2e.yml" to emptyList()))))
        assertNull(none.error)
        assertEquals(
            mapOf(
                "flaky_runs" to 0.0, "passed_on_rerun" to 0.0, "passed_on_later_run" to 0.0, "failed_runs" to 0.0,
                "runs_considered" to 0.0,
            ),
            measured(none),
        )
        assertEquals(listOf(notMeasuredNote("ci.yml, e2e.yml", 0)), findings(none))
    }

    @Test
    fun `a failure and a pass on one commit at the same moment are ordered by id, so a pass with the lower id came first`() {
        val tie = listOf(run(12, 7, sha = "eee"), run(13, 7, "failure", sha = "eee"))
        val outcome = check(ciOnly(clean(18) + tie))
        assertEquals(0.0, measured(outcome)["flaky_runs"])
        assertEquals(1.0, measured(outcome)["failed_runs"])
        assertEquals(emptyList(), outcome.findings)
    }

    @Test
    fun `a look at a run's attempts that fails fails the check, and the run is never counted as not flaky`() {
        // The fake throws for a run it has no answer for, as the client does for a request that fails (CheckRuntime: ERROR).
        val github = ciOnly(clean(19) + run(7, attempt = 2))
        assertFailsWith<NoSuchElementException> { check(github) }
        assertEquals("attempts 7", github.asked.last())
    }

    @Test
    fun `more than fifty flaky runs show the newest fifty and one line for the rest`() {
        // Run n failed three days ago and run n + 1000 passed on its commit two days ago: the newest are e2e's 53 to 51. Of
        // ci.yml, 49 pairs keep the page under 100 runs, so no note of a cut window is added.
        fun pairs(ids: LongRange) = ids.flatMap { id ->
            listOf(run(id, 3, "failure", sha = "%07x".format(id)), run(id + 1000, 2, sha = "%07x".format(id)))
        }
        val github = FakeGitHub(completed = CompletedRuns(mapOf("ci.yml" to pairs(1L..49L), "e2e.yml" to pairs(51L..53L))))
        val outcome = check(github)
        assertEquals(52.0, measured(outcome)["flaky_runs"])
        assertEquals(51, outcome.findings.size)
        assertEquals(List(50) { Severity.MEDIUM } + Severity.LOW, outcome.findings.map { it.severity })
        assertEquals("$ci: and 2 more", findings(outcome).last())
    }

    @Test
    fun `more runs that passed on a re-run than the check looks into is an error before any look`() {
        val refused = ciOnly((1L..41L).map { run(it, attempt = 2) })
        val many = check(refused)
        assertTrue(refused.asked.none { it.startsWith("attempts") })
        assertEquals("41 runs on main passed on a re-run in the last 30 days, over the 40 the check looks into", many.error)
        assertEquals(provenance, many.provenance)
        val github = ciOnly((1L..40L).map { run(it, attempt = 2) }, (1L..40L).associateWith { failedThenPassed })
        val limit = check(github)
        assertEquals(100.0, measured(limit)["flake_pct"])
        assertEquals(40.0, measured(limit)["flaky_runs"])
        assertEquals(40, github.asked.count { it.startsWith("attempts") })
    }

    @Test
    fun `a full listing that does not reach back 30 days says so`() {
        val note = "$ci: the newest 100 completed runs do not reach back 30 days; the runs before them are not counted"
        val full = check(ciOnly(clean(100)))
        assertEquals(100.0, measured(full)["runs_considered"])
        assertEquals(listOf(note), findings(full))
        assertEquals(Severity.LOW, full.findings.single().severity)
        val short = check(ciOnly(clean(99)))
        assertEquals(emptyList(), short.findings)
        assertEquals(99.0, measured(short)["runs_considered"])
        val reaching = check(ciOnly(clean(99) + run(1, daysAgo = 31)))
        assertEquals(emptyList(), reaching.findings)
        assertEquals(99.0, measured(reaching)["runs_considered"])
        val over = check(ciOnly(clean(101)))
        assertEquals(100.0, measured(over)["runs_considered"])
        assertEquals(listOf(note), findings(over))
    }

    @Test
    fun `a run whose jobs were not all listed and show no failure is not counted as flaky, and says so`() {
        val runs = clean(19) + run(7, attempt = 2)
        val unread = check(ciOnly(runs, mapOf(7L to AttemptJobs(120, listOf(AttemptJob(2, "build", "success", null))))))
        assertEquals(0.0, measured(unread)["flaky_runs"])
        assertEquals(
            listOf("$ci: run 7: 1 of the 120 jobs of its attempts were read and none of them failed; it is not counted as flaky"),
            findings(unread),
        )
        assertEquals(Severity.LOW, unread.findings.single().severity)
        val broke = check(ciOnly(runs, mapOf(7L to AttemptJobs(120, listOf(AttemptJob(1, "build", "failure", null))))))
        assertEquals(1.0, measured(broke)["flaky_runs"])
        assertEquals(listOf("$ci: run 7 (0000007) passed on attempt 2; failed before: build"), findings(broke))
    }

    @Test
    fun `the jobs that failed are named once each, by attempt, with the step when there is one`() {
        val jobs = AttemptJobs(
            6,
            listOf(
                AttemptJob(2, "web", "failure", null),
                AttemptJob(1, "server", "failure", "Build and test"),
                AttemptJob(1, "web", "success", null),
                AttemptJob(2, "server", "failure", "Build and test"),
                AttemptJob(2, "images", "timed_out", null),
                AttemptJob(3, "server", "success", null),
            ),
        )
        val outcome = check(ciOnly(clean(19) + run(7, attempt = 3), mapOf(7L to jobs)))
        assertEquals(
            listOf("$ci: run 7 (0000007) passed on attempt 3; failed before: server (Build and test), web, images"),
            findings(outcome),
        )
    }

    @Test
    fun `the findings are the note on a short window, the flaky runs newest first across the workflows, then the other notes`() {
        val listings = mapOf(
            "ci.yml" to listOf(run(1, daysAgo = 5, attempt = 2)),
            "e2e.yml" to listOf(run(2, 2, "failure", sha = "x"), run(3, 1, sha = "x")),
            "quality.yml" to (0L until 100L).map { run(200 + it, conclusion = "cancelled") },
        )
        val github = FakeGitHub(completed = CompletedRuns(listings, mapOf(1L to failedThenPassed)))
        assertEquals(
            listOf(
                notMeasuredNote("ci.yml, e2e.yml, quality.yml", 3),
                ".github/workflows/e2e.yml: run 2 (x000000) failed; run 3 passed later on the same commit",
                "$ci: run 1 (0000001) passed on attempt 2; failed before: build (Run tests)",
                ".github/workflows/quality.yml: the newest 100 completed runs do not reach back 30 days; " +
                    "the runs before them are not counted",
            ),
            findings(check(github)),
        )
    }

    @Test
    fun `the same answers measure the same, whatever order the runs are listed in`() {
        val listed = laterRuns()
        val reversed = listed.mapValues { (_, runs) -> runs.reversed() }
        val shuffled = listed.mapValues { (_, runs) -> runs.shuffled(Random(7)) }
        val expected = check(FakeGitHub(completed = CompletedRuns(listed)))
        assertEquals(expected, check(FakeGitHub(completed = CompletedRuns(reversed))))
        assertEquals(expected, check(FakeGitHub(completed = CompletedRuns(shuffled))))
    }
}
