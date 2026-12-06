package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Budget
import ch.nokillswit.anubis.checks.Budgets
import ch.nokillswit.anubis.manifest.PackManifests
import ch.nokillswit.anubis.checks.CiDurations
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Verdict
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** GitHub as a map: the budgets file, each workflow's successful runs (in the API's newest-first order), each run's jobs. */
internal class FakeGitHub(
    val budgets: String? = null,
    val runs: Map<String, List<WorkflowRun>> = emptyMap(),
    val jobs: Map<Long, List<Job>> = emptyMap(),
) : GitHub {
    val asked = mutableListOf<String>()

    override fun defaultBranch(repo: GitHubRepo) = "main"

    override fun file(repo: GitHubRepo, path: String, ref: String): String? {
        asked += "file $path@$ref"
        return budgets
    }

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? {
        asked += "runs $workflow@$branch limit $limit"
        return runs[workflow]
    }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = jobs.getValue(runId)
}

class BuildTimeTest {
    private val buildTime = PackManifests.builtIn().single { it.id.value == "buildtime.v0" }

    private val repo = CheckContext(RepoRef.of("https://github.com/liveweird/flow"))
    private val start: Instant = Instant.parse("2026-12-01T00:00:00Z")

    private fun run(id: Long) = WorkflowRun(id, start.plusSeconds(id * 3600))

    private fun ok(name: String, seconds: Long) = Job(name, "success", start, start.plusSeconds(seconds))

    private fun budgets(window: Int = 3, rows: String) =
        """{"_readme":"…","trend":{"window":$window},"budgets":{"ci":{"_readme":"…",$rows}}}"""

    private fun refusal(text: String): String = runCatching { Budgets.parse(text) }.exceptionOrNull()?.message.orEmpty()

    @Test
    fun `budgets are the ci rows by job, the trend window, and ignore the readme rows`() {
        val parsed = Budgets.parse(budgets(rows = """"server":{"target":270,"alarm":540,"why":"…"},"web":{"alarm":240.5}"""))
        assertEquals(Budgets(3, mapOf("server" to Budget(270.0, 540.0), "web" to Budget(null, 240.5))), parsed)
        assertEquals(5, Budgets.parse("""{"budgets":{"ci":{}}}""").window)
        assertEquals(5, Budgets.parse("""{"trend":{"ratio":1.25},"budgets":{"ci":{}}}""").window)
        assertEquals(5, Budgets.parse("""{"trend":3,"budgets":{"ci":{}}}""").window)
    }

    @Test
    fun `a budgets file that does not follow the shape is refused with the reason`() {
        assertEquals("scripts/timings/budgets.json is not valid JSON", refusal("{ nope"))
        val window = "scripts/timings/budgets.json: trend.window must be a whole number from 1 to 20"
        listOf("0", "21", "2.5", "\"5\"", "{}").forEach {
            assertEquals(window, refusal("""{"trend":{"window":$it},"budgets":{"ci":{}}}"""), it)
        }
        listOf("""[]""", """{"budgets":[]}""", """{"budgets":{"ci":[]}}""").forEach {
            assertEquals("scripts/timings/budgets.json: it has no budgets.ci object", refusal(it), it)
        }
        val noAlarm = listOf("""{"target":5}""", """{"alarm":"9"}""", """{"alarm":0}""", """{"alarm":-1}""", """{"alarm":1e999}""")
        (noAlarm + listOf("""{"alarm":true}""", """{"alarm":{}}""", """[]""")).forEach {
            val reason = refusal("""{"budgets":{"ci":{"web":$it}}}""")
            assertEquals("scripts/timings/budgets.json: budgets.ci.web has no alarm in seconds", reason, it)
        }
        assertNull(Budgets.parse("""{"budgets":{"ci":{"web":{"alarm":9,"target":"x"}}}}""").ci.getValue("web").target)
    }

    @Test
    fun `each job's median over its last window of successful runs is held against its own budget`() {
        val github = FakeGitHub(
            budgets = budgets(
                rows = """"server":{"target":270,"alarm":540},"web":{"target":100,"alarm":240},"changes":{"alarm":30},
                    "e2e":{"target":420,"alarm":900},"server-tests":{"alarm":480}""",
            ),
            // Newest first, as the API answers; the oldest run (1) falls out of the window of 3.
            runs = mapOf("ci.yml" to listOf(run(4), run(3), run(2), run(1)), "e2e.yml" to listOf(run(10))),
            jobs = mapOf(
                1L to listOf(ok("server", 100), ok("web", 50), ok("changes", 10)),
                2L to listOf(ok("server", 600), ok("web", 130), ok("changes", 10)),
                3L to listOf(ok("server", 560), ok("web", 110), Job("changes", "failure", start, start.plusSeconds(99))),
                4L to listOf(
                    ok("server", 580),
                    ok("web", 90),
                    Job("alert", "skipped", null, null),
                    Job("lint", "success", start, null),
                    Job("queued", "success", null, null),
                ),
                10L to listOf(ok("e2e", 500), ok("Docs build (Linux)", 61)),
            ),
        )
        val outcome = CiDurations(github).run(repo)

        assertEquals(
            listOf(
                // By job name, so the capitalised one comes first.
                "docs_build_linux_median_s" to 61.0,
                "changes_median_s" to 10.0, "changes_alarm_s" to 30.0,
                "e2e_median_s" to 500.0, "e2e_alarm_s" to 900.0,
                "server_median_s" to 580.0, "server_alarm_s" to 540.0,
                "web_median_s" to 110.0, "web_alarm_s" to 240.0,
                "budget_declared" to 1.0, "jobs_over_alarm" to 1.0, "budgets_unmeasured" to 1.0,
            ),
            outcome.measurements.map { it.name to it.value },
        )
        assertEquals(
            listOf(
                ".github/workflows/e2e.yml: job e2e: median 8m20s of 1 run(s) is over the target 7m00s",
                ".github/workflows/ci.yml: job server: median 9m40s of 3 run(s) is over the alarm 9m00s",
                ".github/workflows/ci.yml: job web: median 1m50s of 3 run(s) is over the target 1m40s",
                "scripts/timings/budgets.json: budget ci.server-tests: no successful job of that name in the recent runs",
            ),
            outcome.findings.map { it.toString() },
        )
        assertEquals(Provenance("github-actions-api", "2022-11-28"), outcome.provenance)
        assertEquals(
            listOf(
                "file scripts/timings/budgets.json@main",
                "runs ci.yml@main limit 20",
                "runs e2e.yml@main limit 20",
                "runs quality.yml@main limit 20",
            ),
            github.asked,
        )

        val result = Evaluator.evaluate(repo.repo, buildTime, listOf(CheckResult(CiDurations.ID, outcome, 1)))
        assertEquals(Verdict.FAIL, result.verdict)
        assertEquals(50, result.score)
    }

    @Test
    fun `a repo without budgets is measured, and fails for declaring none`() {
        val github = FakeGitHub(runs = mapOf("quality.yml" to listOf(run(1))), jobs = mapOf(1L to listOf(ok("quality", 75))))
        val outcome = CiDurations(github).run(repo)
        assertEquals(
            listOf("quality_median_s" to 75.0, "budget_declared" to 0.0, "jobs_over_alarm" to 0.0, "budgets_unmeasured" to 0.0),
            outcome.measurements.map { it.name to it.value },
        )
        assertEquals(
            listOf("scripts/timings/budgets.json: no budget declared: the repo has no scripts/timings/budgets.json"),
            outcome.findings.map { it.toString() },
        )
        val result = Evaluator.evaluate(repo.repo, buildTime, listOf(CheckResult(CiDurations.ID, outcome, 1)))
        assertEquals(Verdict.FAIL, result.verdict)
    }

    @Test
    fun `a repo within every alarm passes`() {
        val github = FakeGitHub(
            budgets = budgets(rows = """"server":{"target":520,"alarm":540}"""),
            runs = mapOf("ci.yml" to listOf(run(1))),
            jobs = mapOf(1L to listOf(ok("server", 500))),
        )
        val check = CiDurations(github)
        val outcome = check.run(repo)
        assertEquals(emptyList(), outcome.findings)
        assertTrue(outcome.measurements.map { it.name }.containsAll(check.measures), "every declared measurement is reported")
        assertEquals(Verdict.PASS, Evaluator.evaluate(repo.repo, buildTime, listOf(CheckResult(CiDurations.ID, outcome, 1))).verdict)
    }

    @Test
    fun `two jobs whose names read the same are both held against their budgets, but recorded once`() {
        val github = FakeGitHub(
            budgets = budgets(rows = """"build-x":{"alarm":4}"""),
            runs = mapOf("ci.yml" to listOf(run(1))),
            jobs = mapOf(1L to listOf(ok("build-x", 5), ok("Build X", 6))),
        )
        val outcome = CiDurations(github).run(repo)
        assertEquals(
            listOf("build_x_median_s" to 6.0, "budget_declared" to 1.0, "jobs_over_alarm" to 1.0, "budgets_unmeasured" to 0.0),
            outcome.measurements.map { it.name to it.value },
        )
        assertEquals(
            listOf(
                ".github/workflows/ci.yml: job build-x is not recorded: its name reads as build_x, like job Build X",
                ".github/workflows/ci.yml: job build-x: median 5s of 1 run(s) is over the alarm 4s",
            ),
            outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `what cannot be measured is an error, never a verdict`() {
        val local = CiDurations(FakeGitHub()).run(CheckContext(RepoRef.of("/Users/me/Sources/flow")))
        assertEquals(CheckOutcome.failed("/Users/me/Sources/flow is not a github.com repository"), local)
        val broken = CiDurations(FakeGitHub(budgets = "[]")).run(repo)
        assertEquals("scripts/timings/budgets.json: it has no budgets.ci object", broken.error)
        assertEquals(Provenance("github-actions-api", "2022-11-28"), broken.provenance)
        val noWorkflow = CiDurations(FakeGitHub(), workflows = listOf("ci.yml"), runsPerWorkflow = 3).run(repo)
        assertEquals("none of ci.yml exists on main", noWorkflow.error)
    }

    @Test
    fun `job names become measurement names, durations read as ci-times shows them, medians split the middle`() {
        assertEquals("server_tests", CiDurations.measurementKey("server-tests"))
        assertEquals("job", CiDurations.measurementKey("—"))
        assertEquals("a".repeat(52), CiDurations.measurementKey("a".repeat(60)))
        assertEquals("a".repeat(51), CiDurations.measurementKey("a".repeat(51) + "-b"))
        assertEquals(listOf("45s", "3m05s", "1h02m", "0s"), listOf(45.0, 185.0, 3725.0, 0.4).map(CiDurations::human))
        assertEquals(2.0, CiDurations.median(listOf(3.0, 1.0, 2.0)))
        assertEquals(2.5, CiDurations.median(listOf(4.0, 1.0, 2.0, 3.0)))
    }

    @Test
    fun `the built-in catalog ships buildtime-v0 over ci-durations`() {
        val catalog = Catalog.builtIn(FakeGitHub())
        assertEquals(listOf(PackId("buildtime.v0")), catalog.packs.map { it.id })
        assertEquals(CiDurations.ID, catalog.check(CiDurations.ID).id)
    }
}
