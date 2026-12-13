package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiCoverage
import ch.nokillswit.anubis.checks.CiFlakeRate
import ch.nokillswit.anubis.checks.PyramidShape
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `tests.v1` as the engine runs it: the `coverage`, `flake-rate` and `pyramid-shape` checks through the planner and the assessor,
 * over the fixture repos and the artifacts of [GoldenAnswers] (the fixture's own, or the [CiArtifact] a test passes: what a repo's CI
 * uploaded).
 */
class TestsV1PackTest {
    private val pack = PackId("tests.v1")
    private val kover =
        """<report><counter type="BRANCH" missed="4" covered="16"/><counter type="LINE" missed="6" covered="94"/></report>"""

    private fun summary(lines: Int, branches: Int) =
        """{"total":{"lines":{"total":100,"covered":$lines},"branches":{"total":100,"covered":$branches}}}"""

    private fun uploaded(vararg files: Pair<String, String>) = CiArtifact(
        FakeArtifacts.run(GoldenAnswers.now.minus(Duration.ofDays(2))),
        FakeArtifacts.zip(linkedMapOf(*files)),
    )

    /** GitHub with [count] default-branch `ci.yml` runs, an hour apart, the first [flaky] of them green only on a re-run. */
    private fun completed(count: Int, flaky: Int = 0): GitHub {
        val runs = (1..count).map { n ->
            val created = GoldenAnswers.now.minus(Duration.ofHours(n.toLong()))
            CompletedRun(n.toLong(), created, "success", if (n <= flaky) 2 else 1, "%040x".format(n), "main", "push")
        }
        val failedThenPassed =
            AttemptJobs(2, listOf(AttemptJob(1, "build", "failure", "Run tests"), AttemptJob(2, "build", "success", null)))
        return FakeGitHub(completed = CompletedRuns(mapOf("ci.yml" to runs), (1..flaky).associate { it.toLong() to failedThenPassed }))
    }

    private fun assess(
        fixture: String,
        artifacts: CiArtifacts = GoldenAnswers.artifacts(fixture),
        github: GitHub = GoldenAnswers.github(fixture),
    ): PackResult {
        val clients = testClients(github, GoldenAnswers.maven(), GoldenAnswers.npm(), GoldenAnswers.images(), artifacts)
        val repo = RepoRef.of("https://github.com/liveweird/$fixture")
        val plan = Planner(Catalog.builtIn(clients, GoldenAnswers.clock)).plan(listOf(repo), listOf(pack))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.single()
    }

    private fun decided(result: PackResult): List<String> =
        result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }

    @Test
    fun `the pack is incubating, bars on the coverage and the flake rate, none on the pyramid, only the coverage needs reports`() {
        val found = Goldens.catalog("kotlin-service").pack(pack)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("tests", found.dimension)
        assertEquals(listOf(CiCoverage.ID, CiFlakeRate.ID, PyramidShape.ID), found.checks)
        assertEquals(
            listOf(
                "coverage.jvm_line_pct >= 90", "coverage.jvm_branch_pct >= 75", "coverage.web_line_pct >= 90",
                "coverage.web_branch_pct >= 75", "coverage.artifact_age_days <= 14", "flake-rate.flake_pct <= 5",
            ),
            found.thresholds.map { it.toString() },
        )
        assertTrue(found.thresholds.none { it.measurement.check == PyramidShape.ID })
        assertEquals(mapOf(CiCoverage.ID to setOf(Trait.CI_REPORTS)), found.appliesTo)
    }

    @Test
    fun `a repo whose reports keep every bar passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(
            listOf(
                "coverage.jvm_line_pct >= 90: HOLDS at 94", "coverage.jvm_branch_pct >= 75: HOLDS at 80",
                "coverage.web_line_pct >= 90: HOLDS at 92", "coverage.web_branch_pct >= 75: HOLDS at 80",
                "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate.flake_pct <= 5: HOLDS at 2.5",
            ),
            decided(result),
        )
    }

    @Test
    fun `a repo that publishes the web half only, with a bar broken, fails, as a broken bar outranks a half not measured`() {
        val result = assess("slow-ci")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf(
                "coverage.jvm_line_pct >= 90: UNMEASURED", "coverage.jvm_branch_pct >= 75: UNMEASURED",
                "coverage.web_line_pct >= 90: BREAKS at 25", "coverage.web_branch_pct >= 75: UNMEASURED",
                "coverage.artifact_age_days <= 14: HOLDS at 2", "flake-rate.flake_pct <= 5: BREAKS at 12",
            ),
            decided(result),
        )
    }

    @Test
    fun `both halves with the web lines at 25 fail on that bar alone`() {
        val low = FakeArtifacts(uploaded("kover/report.xml" to kover, "coverage-summary.json" to summary(25, 80)))
        val result = assess("kotlin-service", low)
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf("HOLDS", "HOLDS", "BREAKS", "HOLDS", "HOLDS", "HOLDS"),
            result.thresholds.map { it.outcome.name },
        )
    }

    @Test
    fun `a repo that publishes one half only, whose bars it keeps, is an ERROR until it publishes both, never a pass`() {
        val webOnly = assess("kotlin-service", FakeArtifacts(uploaded("coverage-summary.json" to summary(95, 80))))
        assertEquals(Verdict.ERROR, webOnly.verdict, webOnly.toString())
        assertEquals(
            listOf("UNMEASURED", "UNMEASURED", "HOLDS", "HOLDS", "HOLDS", "HOLDS"),
            webOnly.thresholds.map { it.outcome.name },
        )
        val jvmOnly = assess("kotlin-service", FakeArtifacts(uploaded("kover/report.xml" to kover)))
        assertEquals(Verdict.ERROR, jvmOnly.verdict, jvmOnly.toString())
        assertEquals(
            listOf("HOLDS", "HOLDS", "UNMEASURED", "UNMEASURED", "HOLDS", "HOLDS"),
            jvmOnly.thresholds.map { it.outcome.name },
        )
    }

    @Test
    fun `a repo that names the reports artifact but has none, or whose CI fails, is an ERROR with every bar unmeasured`() {
        val none = assess("kotlin-service", FakeArtifacts())
        assertEquals(Verdict.ERROR, none.verdict, none.toString())
        assertEquals(List(5) { "UNMEASURED" } + "HOLDS", none.thresholds.map { it.outcome.name })
        assertEquals(Verdict.ERROR, assess("kotlin-service", FakeArtifacts(failure = "GitHub answered 503 for /x")).verdict)
    }

    @Test
    fun `a repo that publishes no reports is judged by its flake rate alone, its coverage bars not applicable`() {
        val short = assess("neglected")
        assertEquals(Verdict.ERROR, short.verdict, short.toString())
        assertEquals(0, short.score)
        assertEquals(List(5) { "NOT_APPLICABLE" } + "UNMEASURED", short.thresholds.map { it.outcome.name })
        val steady = assess("neglected", github = completed(20))
        assertEquals(Verdict.PASS, steady.verdict, steady.toString())
        assertEquals(100, steady.score)
        assertEquals("flake-rate.flake_pct <= 5: HOLDS at 0", decided(steady).last())
        assertEquals(Verdict.ERROR, assess("docs-only").verdict)
    }

    @Test
    fun `one flaky run in twenty keeps the bar and two break it, whatever the coverage`() {
        val one = assess("kotlin-service", github = completed(20, flaky = 1))
        assertEquals(Verdict.PASS, one.verdict, one.toString())
        assertEquals("flake-rate.flake_pct <= 5: HOLDS at 5", decided(one).last())
        val two = assess("kotlin-service", github = completed(20, flaky = 2))
        assertEquals(Verdict.FAIL, two.verdict, two.toString())
        assertEquals(List(5) { "HOLDS" } + "BREAKS", two.thresholds.map { it.outcome.name })
        assertEquals("flake-rate.flake_pct <= 5: BREAKS at 10", decided(two).last())
    }

    @Test
    fun `the pyramid is measured beside the bars and decides nothing`() {
        val ids = listOf(CiCoverage.ID, CiFlakeRate.ID, PyramidShape.ID)
        val keeping = assess("kotlin-service")
        assertEquals(Verdict.PASS, keeping.verdict, keeping.toString())
        assertEquals(6, keeping.thresholds.size)
        assertEquals(ids, keeping.checks.map { it.check })
        val pyramid = keeping.checks.last()
        assertEquals(8.0, pyramid.measurement("tests")?.value)
        assertEquals(62.5, pyramid.measurement("unit_share_pct")?.value)
        assertEquals(12.5, pyramid.measurement("e2e_share_pct")?.value)
        assertEquals(0.0, pyramid.measurement("inversions")?.value)
        val upsideDown = assess("neglected", github = completed(20))
        assertEquals(Verdict.PASS, upsideDown.verdict, upsideDown.toString())
        assertEquals(100, upsideDown.score)
        assertEquals(listOf(CiFlakeRate.ID, PyramidShape.ID), upsideDown.checks.map { it.check })
        assertEquals(1.0, upsideDown.checks.last().measurement("inversions")?.value)
        val untested = assess("suppressed", github = completed(20))
        assertEquals(Verdict.PASS, untested.verdict, untested.toString())
        assertEquals(0.0, untested.checks.last().measurement("tests")?.value)
        assertEquals(1.0, untested.checks.last().measurement("test_files")?.value)
        assertNull(untested.checks.last().measurement("unit_share_pct"))
    }
}
