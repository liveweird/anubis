package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.report.TextReport
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `buildtime.v1` as the engine runs it: the planner and the assessor over the fixture repos, and the workspace it opens. */
class BuildTimeV1PackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC)
    private val start = Instant.parse("2026-12-01T00:00:00Z")

    private fun repo(name: String) = RepoRef.of("https://github.com/liveweird/$name")

    private fun builds(vararg seconds: Long): FakeGitHub {
        val ids = seconds.indices.map { it + 1L }
        return FakeGitHub(
            budgets = """{"budgets":{"ci":{"build":{"target":300,"alarm":600}}}}""",
            runs = mapOf("ci.yml" to ids.reversed().map { WorkflowRun(it, start.plusSeconds(it * 3600)) }),
            jobs = ids.associateWith { listOf(Job("build", "success", start, start.plusSeconds(seconds[it.toInt() - 1]))) },
        )
    }

    private class CountingWorkspace(private val inner: Workspace) : Workspace {
        val opens = AtomicInteger()

        override fun open(repo: RepoRef) = inner.open(repo).also { opens.incrementAndGet() }
    }

    private fun assess(github: FakeGitHub, workspace: Workspace, fixture: String, vararg packs: String): Run {
        val catalog = Catalog.builtIn(github, FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(repo(fixture)), packs.map(::PackId))
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan)
    }

    private fun fixture(name: String) = CountingWorkspace { DirectoryTree(TestGit.fixture(name)) }

    private fun v1(run: Run): PackResult = run.results.single { it.pack == PackId("buildtime.v1") }

    @Test
    fun `the pack is available and holds ci-job-times to its alarms and to half its time-outs`() {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val pack = catalog.pack(PackId("buildtime.v1"))!!
        assertEquals(PackStatus.AVAILABLE, pack.status)
        assertEquals("build-times", pack.dimension)
        assertEquals(listOf("ci-job-times"), pack.checks.map { it.value })
        assertEquals(
            listOf(
                "ci-job-times.budget_declared >= 1", "ci-job-times.jobs_p90_over_alarm <= 0", "ci-job-times.timeout_use_pct <= 50",
                "ci-job-times.jobs_timeout_unknown <= 0",
            ),
            pack.thresholds.map { "${it.measurement} ${if (it.limit() == 1.0) ">=" else "<="} ${it.limit().toInt()}" },
        )
        assertEquals(emptyMap(), pack.appliesTo)
    }

    @Test
    fun `a repo within its alarm and its time-outs passes, read from the snapshot of the repo`() {
        val workspace = fixture("kotlin-service")
        val run = assess(builds(200, 250, 300), workspace, "kotlin-service", "buildtime.v1")
        val result = v1(run)
        assertEquals(Verdict.PASS, result.verdict, TextReport.render(run))
        assertEquals(List(4) { ThresholdOutcome.HOLDS }, result.thresholds.map { it.outcome })
        val measured = result.checks.single().outcome.measurements.associate { it.name to it.value }
        assertEquals(1.0, measured["budget_declared"])
        assertEquals(0.0, measured["jobs_p90_over_alarm"])
        assertEquals(0.0, measured["jobs_timeout_unknown"])
        assertEquals(1.0, measured["jobs_without_timeout"])
        assertEquals(300.0 / 21600.0 * 100, measured["timeout_use_pct"])
        assertEquals(
            listOf(".github/workflows/ci.yml:4: job build has no timeout-minutes: GitHub's 360 minutes apply"),
            result.checks.single().outcome.findings.map { it.toString() },
        )
        assertEquals(1, workspace.opens.get())
    }

    @Test
    fun `a job over its alarm fails the pack, and a repo that declares no budgets fails it too`() {
        val over = v1(assess(builds(700, 650), fixture("kotlin-service"), "kotlin-service", "buildtime.v1"))
        assertEquals(Verdict.FAIL, over.verdict)
        assertEquals(
            listOf(ThresholdOutcome.HOLDS, ThresholdOutcome.BREAKS, ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS),
            over.thresholds.map { it.outcome },
        )
        val none = v1(assess(builds(10), fixture("docs-only"), "docs-only", "buildtime.v1"))
        assertEquals(Verdict.FAIL, none.verdict)
        assertEquals(ThresholdOutcome.BREAKS, none.thresholds.first().outcome)
    }

    @Test
    fun `two runs over the same snapshot and the same answers measure the same`() {
        fun outcomes() = assess(builds(200, 250, 300), fixture("kotlin-service"), "kotlin-service", "buildtime.v1").results.flatMap { r ->
            r.checks.map { it.outcome }
        }
        assertEquals(outcomes(), outcomes())
    }

    @Test
    fun `a run of buildtime-v0 alone never opens the workspace, and one with buildtime-v1 opens it once`() {
        val alone = fixture("kotlin-service")
        val run = assess(builds(200), alone, "kotlin-service", "buildtime.v0")
        assertEquals(0, alone.opens.get())
        assertEquals(Verdict.PASS, run.results.single().verdict, TextReport.render(run))

        val both = fixture("kotlin-service")
        val together = assess(builds(200), both, "kotlin-service", "buildtime.v0", "buildtime.v1")
        assertEquals(1, both.opens.get())
        assertEquals(2, together.results.size)
        assertEquals(listOf("ci-durations", "ci-job-times"), together.results.map { it.checks.single().check.value })
    }

    @Test
    fun `a repo that cannot be read is an ERROR of buildtime-v1 only, and buildtime-v0 still measures`() {
        val broken = Workspace { throw RepoUnreadable("kotlin-service: git failed") }
        val run = assess(builds(200), broken, "kotlin-service", "buildtime.v0", "buildtime.v1")
        val result = v1(run)
        assertEquals(Verdict.ERROR, result.verdict)
        assertTrue(result.checks.single().outcome.error.orEmpty().contains("kotlin-service: git failed"), TextReport.render(run))
        assertEquals(Verdict.PASS, run.results.single { it.pack == PackId("buildtime.v0") }.verdict)
    }
}
