package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiCoverage
import ch.nokillswit.anubis.checks.CiFlakeRate
import ch.nokillswit.anubis.checks.PyramidShape
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.model.plain
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `tests.v2` as the engine runs it, beside `tests.v1`: the same coverage and pyramid, and `flake-rate-v2` for `flake-rate`. What
 * `tests.v1` decides is pinned by hand in [GoldensTest] and [TestsV1PackTest]; here v2 decides the same where the two readings agree,
 * leaves out the failures that are no test's, and decides what v1 cannot (over 40 runs that passed on a re-run).
 */
class TestsV2PackTest {
    private val v1 = PackId("tests.v1")
    private val v2 = PackId("tests.v2")

    private fun assess(fixture: String, github: GitHub = GoldenAnswers.github(fixture)): Map<PackId, PackResult> {
        val artifacts = GoldenAnswers.artifacts(fixture)
        val clients = testClients(github, GoldenAnswers.maven(), GoldenAnswers.npm(), GoldenAnswers.images(), artifacts)
        val repo = RepoRef.of("https://github.com/liveweird/$fixture")
        val plan = Planner(Catalog.builtIn(clients, GoldenAnswers.clock)).plan(listOf(repo), listOf(v1, v2))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.associateBy { it.pack }
    }

    private fun decided(result: PackResult): List<String> =
        result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }

    /** [reruns] runs of `ci.yml`, [hours] apart, each green only on a re-run after a failed job, and nothing else: a busy repo. */
    private fun busy(reruns: Int, hours: Long = 12, step: String = "Run tests"): GitHub {
        val runs = (1..reruns).map { n ->
            CompletedRun(n.toLong(), GoldenAnswers.now.minus(Duration.ofHours(hours * n)), "success", 2, "%040x".format(n), "main", "push")
        }
        val failedThenPassed =
            AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", step), AttemptJob(2, "build", "success", null)))
        return FakeGitHub(completed = CompletedRuns(mapOf("ci.yml" to runs), (1..reruns).associate { it.toLong() to failedThenPassed }))
    }

    @Test
    fun `the pack is incubating, tests-v1's checks and bars with flake-rate-v2 for flake-rate, only the coverage needs reports`() {
        val found = Goldens.catalog("kotlin-service").pack(v2)!!
        val old = Goldens.catalog("kotlin-service").pack(v1)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("tests", found.dimension)
        assertEquals(listOf(CiCoverage.ID, CiFlakeRate.ID_V2, PyramidShape.ID), found.checks)
        assertEquals(old.thresholds.map { it.toString().replace("flake-rate.", "flake-rate-v2.") }, found.thresholds.map { it.toString() })
        assertEquals(mapOf(CiCoverage.ID to setOf(Trait.CI_REPORTS)), found.appliesTo)
    }

    @Test
    fun `where v1's reading and v2's agree, the two packs decide alike, the fixture repos over`() {
        for (fixture in Goldens.repos() - "slow-ci") {
            val results = assess(fixture)
            val first = results.getValue(v1)
            val second = results.getValue(v2)
            assertEquals(first.verdict, second.verdict, fixture)
            assertEquals(first.score, second.score, fixture)
            assertEquals(decided(first).map { it.replace("flake-rate.", "flake-rate-v2.") }, decided(second), fixture)
        }
    }

    @Test
    fun `a failure that is no test's counts in v1 and not in v2`() {
        // One of slow-ci's three flaky runs broke at an image build.
        val slow = assess("slow-ci")
        assertEquals("flake-rate.flake_pct <= 5: BREAKS at 12", decided(slow.getValue(v1)).last())
        assertEquals("flake-rate-v2.flake_pct <= 5: BREAKS at 8", decided(slow.getValue(v2)).last())
        val outage = assess("neglected", busy(20, step = "Build images"))
        assertEquals(Verdict.FAIL, outage.getValue(v1).verdict)
        assertEquals(Verdict.PASS, outage.getValue(v2).verdict)
        assertEquals(20.0, outage.getValue(v2).checks.single { it.check == CiFlakeRate.ID_V2 }.measurement("flaky_elsewhere")?.value)
    }

    @Test
    fun `over forty re-runs v1 is an error and v2 reads the newest, never a pass it has not looked at`() {
        val results = assess("neglected", busy(45))
        val first = results.getValue(v1)
        val second = results.getValue(v2)
        assertEquals(Verdict.ERROR, first.verdict, first.toString())
        assertEquals("flake-rate.flake_pct <= 5: UNMEASURED", decided(first).last())
        assertEquals(Verdict.FAIL, second.verdict, second.toString())
        assertEquals("flake-rate-v2.flake_pct <= 5: BREAKS at 100", decided(second).last())
        assertEquals(5.0, second.checks.single { it.check == CiFlakeRate.ID_V2 }.measurement("runs_unlooked")?.value)
        assertTrue(second.checks.single { it.check == CiFlakeRate.ID_V2 }.outcome.findings.any { "were not looked into" in it.message })
    }

    @Test
    fun `over forty re-runs that reach back under seven days the rate is left out, so the bar is an error, as in v1`() {
        val second = assess("neglected", busy(45, hours = 1)).getValue(v2)
        assertEquals(Verdict.ERROR, second.verdict, second.toString())
        assertEquals("flake-rate-v2.flake_pct <= 5: UNMEASURED", decided(second).last())
        assertEquals(5.0, second.checks.single { it.check == CiFlakeRate.ID_V2 }.measurement("runs_unlooked")?.value)
    }
}
