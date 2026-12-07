package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiJobTimes
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoFile
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoTree
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CiJobTimesTest {
    private val repo = RepoRef.of("https://github.com/liveweird/flow")
    private val start: Instant = Instant.parse("2026-12-01T00:00:00Z")
    private val budgetsPath = "scripts/timings/budgets.json"
    private val ciPath = ".github/workflows/ci.yml"
    private val e2ePath = ".github/workflows/e2e.yml"

    private fun run(id: Long, at: Instant = start.plusSeconds(id * 3600)) = WorkflowRun(id, at)

    private fun ok(name: String, seconds: Long) = Job(name, "success", start, start.plusSeconds(seconds))

    private fun budgets(rows: String) = """{"trend":{"window":3},"budgets":{"ci":{"_readme":"…",$rows}}}"""

    private fun context(files: Map<String, String>, at: RepoRef = repo): CheckContext =
        CheckContext(at, LazyRepoSource(FakeWorkspace(mapOf(at.name to MemoryTree(files))), at))

    private fun measured(outcome: CheckOutcome): Map<String, Double> = outcome.measurements.associate { it.name to it.value }

    private val workflow = """
        name: ci
        on: [push]
        jobs:
          server:
            runs-on: ubuntu-latest
            timeout-minutes: 15
          web:
            name: web
            runs-on: ubuntu-latest
          changes:
            timeout-minutes: ${'$'}{{ inputs.minutes }}
          journeys:
            name: Browser journeys
            uses: ./.github/workflows/e2e.yml
    """.trimIndent()

    private val e2e = """
        on: workflow_call
        jobs:
          e2e:
            timeout-minutes: 30
    """.trimIndent()

    @Test
    fun `each job's p90 is held against its alarm and against its time-out, and what is not known says so`() {
        val github = FakeGitHub(
            runs = mapOf("ci.yml" to listOf(run(4), run(3), run(2), run(1))),
            jobs = mapOf(
                1L to listOf(ok("server", 100), ok("web", 50), ok("changes", 10), ok("orphan", 5)),
                2L to listOf(ok("server", 600), ok("web", 130), ok("changes", 10), Job("web", "failure", start, start.plusSeconds(999))),
                3L to listOf(ok("server", 560), ok("web", 110), ok("changes", 12)),
                4L to listOf(ok("server", 580), ok("web", 90), ok("Browser journeys / e2e", 900), Job("skipped", "skipped", null, null)),
            ),
        )
        val files = mapOf(
            budgetsPath to budgets(""""server":{"target":270,"alarm":540},"web":{"target":100,"alarm":240},"gone":{"alarm":30}"""),
            ciPath to workflow,
            ".github/workflows/e2e.yml" to e2e,
        )
        val check = CiJobTimes(github)
        val outcome = check.run(context(files))

        assertEquals(
            listOf(
                "browser_journeys_e2e_median_s" to 900.0, "browser_journeys_e2e_p90_s" to 900.0, "browser_journeys_e2e_timeout_s" to 1800.0,
                "changes_median_s" to 10.0, "changes_p90_s" to 12.0,
                "orphan_median_s" to 5.0, "orphan_p90_s" to 5.0,
                "server_median_s" to 570.0, "server_p90_s" to 600.0, "server_timeout_s" to 900.0, "server_alarm_s" to 540.0,
                "web_median_s" to 100.0, "web_p90_s" to 130.0, "web_timeout_s" to 21600.0, "web_alarm_s" to 240.0,
                "budget_declared" to 1.0, "jobs_p90_over_alarm" to 1.0, "timeout_use_pct" to 600.0 / 900.0 * 100,
                "jobs_over_target" to 2.0, "jobs_without_timeout" to 1.0, "budgets_unmeasured" to 1.0,
            ),
            outcome.measurements.map { it.name to it.value },
        )
        assertEquals(
            listOf(
                "$ciPath:10: job changes: timeout-minutes is not a positive number, so its time-out is not known",
                "$ciPath: job orphan: it is not declared in $ciPath, so its time-out is not known",
                "$ciPath: job server: p90 10m00s of 4 run(s) is 67% of its time-out 15m00s, over the 50% headroom",
                "$ciPath: job server: p90 10m00s of 4 run(s) is over the alarm 9m00s",
                "$ciPath:7: job web has no timeout-minutes: GitHub's 360 minutes apply",
                "$ciPath: job web: p90 2m10s of 4 run(s) is over the target 1m40s",
                "$budgetsPath: budget ci.gone: no successful job of that name in the recent runs",
            ),
            outcome.findings.map { it.toString() },
        )
        assertEquals(Provenance("github-actions-api", "2022-11-28"), outcome.provenance)
        assertTrue(measured(outcome).keys.containsAll(check.measures), "every declared measurement is reported")
        // The budgets and workflows come from the snapshot: GitHub is asked only about the runs.
        assertEquals(listOf("runs ci.yml@main limit 20", "runs e2e.yml@main limit 20", "runs quality.yml@main limit 20"), github.asked)
    }

    @Test
    fun `the same snapshot and the same answers measure the same, whatever order the runs are listed in`() {
        fun outcome(runs: List<WorkflowRun>, window: Int = 20): CheckOutcome {
            val jobs = mapOf(1L to listOf(ok("build", 10)), 2L to listOf(ok("build", 70)))
            val github = FakeGitHub(runs = mapOf("ci.yml" to runs), jobs = jobs)
            return CiJobTimes(github, runsPerWorkflow = window).run(context(mapOf(ciPath to "jobs:\n  build:\n    timeout-minutes: 5\n")))
        }
        val same = start.plusSeconds(60)
        val forward = outcome(listOf(run(1, same), run(2, same)))
        assertEquals(forward, outcome(listOf(run(2, same), run(1, same))))
        assertEquals(forward, outcome(listOf(run(1, same), run(2, same))))
        // A window of one takes the newest run by creation time, then by run id: run 2, never the one listed last.
        assertEquals(70.0, measured(outcome(listOf(run(2, same), run(1, same)), window = 1)).getValue("build_p90_s"))
        assertEquals(70.0, measured(outcome(listOf(run(1, same), run(2, same)), window = 1)).getValue("build_p90_s"))
    }

    @Test
    fun `only the newest runs of the window count`() {
        val github = FakeGitHub(
            runs = mapOf("ci.yml" to listOf(run(4), run(3), run(2), run(1))),
            jobs = listOf(900L, 10L, 20L, 30L).withIndex().associate { (i, seconds) -> i + 1L to listOf(ok("build", seconds)) },
        )
        val outcome = CiJobTimes(github, runsPerWorkflow = 3).run(context(mapOf(ciPath to "jobs:\n  build:\n    timeout-minutes: 1\n")))
        val build = measured(outcome)
        assertEquals(listOf(20.0, 30.0), listOf(build.getValue("build_median_s"), build.getValue("build_p90_s")))
        assertEquals(50.0, measured(outcome).getValue("timeout_use_pct"))
        assertTrue(outcome.findings.none { it.message.contains("headroom") }, "50% is within the headroom")
    }

    @Test
    fun `the p90 is the nearest rank, ceil of nine tenths of the count`() {
        fun p90(count: Int) = CiJobTimes.percentile90((count downTo 1).map { it * 1.0 })
        // The values are 1..count, so the p90 is its own rank.
        assertEquals(listOf(1.0, 2.0, 5.0, 9.0, 9.0, 10.0, 18.0, 27.0), listOf(1, 2, 5, 10, 9, 11, 20, 30).map(::p90))
    }

    @Test
    fun `a repo without budgets is measured, and declares none`() {
        val github = FakeGitHub(runs = mapOf("quality.yml" to listOf(run(1))), jobs = mapOf(1L to listOf(ok("quality", 75))))
        val files = mapOf(".github/workflows/quality.yml" to "jobs:\n  quality:\n    timeout-minutes: 10\n")
        val outcome = CiJobTimes(github).run(context(files))
        assertEquals(
            mapOf(
                "quality_median_s" to 75.0, "quality_p90_s" to 75.0, "quality_timeout_s" to 600.0, "budget_declared" to 0.0,
                "jobs_p90_over_alarm" to 0.0, "timeout_use_pct" to 12.5, "jobs_over_target" to 0.0, "jobs_without_timeout" to 0.0,
                "budgets_unmeasured" to 0.0,
            ),
            measured(outcome),
        )
        assertEquals(
            listOf("$budgetsPath: no budget declared: the repo has no $budgetsPath"),
            outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `a job of a workflow the snapshot does not have has no known time-out, and is left out of the use`() {
        val github = FakeGitHub(runs = mapOf("e2e.yml" to listOf(run(1))), jobs = mapOf(1L to listOf(ok("journeys", 120))))
        val outcome = CiJobTimes(github).run(context(mapOf(budgetsPath to budgets(""""journeys":{"alarm":300}"""))))
        assertEquals(
            mapOf(
                "journeys_median_s" to 120.0, "journeys_p90_s" to 120.0, "journeys_alarm_s" to 300.0, "budget_declared" to 1.0,
                "jobs_p90_over_alarm" to 0.0, "timeout_use_pct" to 0.0, "jobs_over_target" to 0.0, "jobs_without_timeout" to 0.0,
                "budgets_unmeasured" to 0.0,
            ),
            measured(outcome),
        )
        assertEquals(
            listOf("$e2ePath: job journeys: it is not declared in $e2ePath, so its time-out is not known"),
            outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `two jobs whose names read the same are both held against their budgets, but recorded once`() {
        val github = FakeGitHub(runs = mapOf("ci.yml" to listOf(run(1))), jobs = mapOf(1L to listOf(ok("build-x", 5), ok("Build X", 6))))
        val rows = budgets(""""build-x":{"alarm":4},"Build X":{"alarm":4}""")
        val files = mapOf(budgetsPath to rows, ciPath to "jobs:\n  build-x: {}\n  Build X: {}\n")
        val outcome = CiJobTimes(github).run(context(files))
        assertEquals(
            listOf(
                "build_x_median_s", "build_x_p90_s", "build_x_timeout_s", "build_x_alarm_s", "budget_declared", "jobs_p90_over_alarm",
                "timeout_use_pct", "jobs_over_target", "jobs_without_timeout", "budgets_unmeasured",
            ),
            outcome.measurements.map { it.name },
        )
        assertEquals(2.0, measured(outcome).getValue("jobs_p90_over_alarm"))
        assertEquals(
            listOf("$ciPath: job build-x is not recorded: its name reads as build_x, like job Build X"),
            outcome.findings.map { it.toString() }.filter { "not recorded" in it },
        )
    }

    private fun failure(files: Map<String, String>, github: FakeGitHub = FakeGitHub(), at: CheckContext = context(files)): String? =
        CiJobTimes(github).run(at).also { assertEquals(emptyList(), it.measurements) }.error

    @Test
    fun `what cannot be measured is an error, never a verdict`() {
        val local = RepoRef.of("/Users/me/Sources/flow")
        assertEquals(
            CheckOutcome.failed("/Users/me/Sources/flow is not a github.com repository"),
            CiJobTimes(FakeGitHub()).run(context(emptyMap(), local)),
        )
        assertEquals("$budgetsPath: it has no budgets.ci object", failure(mapOf(budgetsPath to "[]")))
        assertEquals("$ciPath has no jobs", failure(mapOf(ciPath to "on: push")))
        val oversize = mapOf(ciPath to "x".repeat(4 * 1024 * 1024 + 1))
        assertEquals("$ciPath is 4194305 bytes, over the 4194304 bytes read", failure(oversize))
        val unreadable = object : RepoTree {
            override val commit: String? = null
            override val files = listOf(RepoFile(ciPath, 10))
            override fun head(path: String, maxBytes: Int): String? = null
        }
        val source = CheckContext(repo, LazyRepoSource({ unreadable }, repo))
        assertEquals("$ciPath is listed but cannot be read", failure(emptyMap(), at = source))
        assertEquals("none of ci.yml, e2e.yml, quality.yml exists on main", failure(emptyMap()))
        val noRuns = FakeGitHub(runs = mapOf("ci.yml" to emptyList()))
        assertEquals("no successful run of ci.yml, e2e.yml, quality.yml on main", failure(emptyMap(), noRuns))
        val noJobs = FakeGitHub(runs = mapOf("ci.yml" to listOf(run(1))), jobs = mapOf(1L to listOf(Job("build", "failure", start, start))))
        assertEquals("no successful run of ci.yml, e2e.yml, quality.yml on main", failure(emptyMap(), noJobs))
        val error = CiJobTimes(FakeGitHub()).run(context(mapOf(budgetsPath to "[]"))).provenance
        assertEquals(Provenance("github-actions-api", "2022-11-28"), error)
    }
}
