package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiCoverage
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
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

/**
 * `tests.v1` as the engine runs it: the `coverage` check through the planner and the assessor, over the fixture repos and the
 * artifacts of [GoldenAnswers] (the fixture's own, or the [CiArtifact] a test passes: what a repo's CI uploaded).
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

    private fun assess(fixture: String, artifacts: CiArtifacts = GoldenAnswers.artifacts(fixture)): PackResult {
        val clients = testClients(
            GoldenAnswers.github(fixture), GoldenAnswers.maven(), GoldenAnswers.npm(), GoldenAnswers.images(), artifacts,
        )
        val repo = RepoRef.of("https://github.com/liveweird/$fixture")
        val plan = Planner(Catalog.builtIn(clients, GoldenAnswers.clock)).plan(listOf(repo), listOf(pack))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.single()
    }

    private fun decided(result: PackResult): List<String> =
        result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }

    @Test
    fun `the pack is incubating, holds the coverage check to the user's provisional bars, and applies to the repos that publish reports`() {
        val found = Goldens.catalog("kotlin-service").pack(pack)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("tests", found.dimension)
        assertEquals(listOf(CiCoverage(FakeArtifacts(), GoldenAnswers.clock).id), found.checks)
        assertEquals(
            listOf(
                "coverage.jvm_line_pct >= 90", "coverage.jvm_branch_pct >= 75", "coverage.web_line_pct >= 90",
                "coverage.web_branch_pct >= 75", "coverage.artifact_age_days <= 14",
            ),
            found.thresholds.map { it.toString() },
        )
        assertEquals(mapOf(found.checks.single() to setOf(Trait.CI_REPORTS)), found.appliesTo)
    }

    @Test
    fun `a repo whose reports keep every bar passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(
            listOf(
                "coverage.jvm_line_pct >= 90: HOLDS at 94", "coverage.jvm_branch_pct >= 75: HOLDS at 80",
                "coverage.web_line_pct >= 90: HOLDS at 92", "coverage.web_branch_pct >= 75: HOLDS at 80",
                "coverage.artifact_age_days <= 14: HOLDS at 2",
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
                "coverage.artifact_age_days <= 14: HOLDS at 2",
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
            listOf("HOLDS", "HOLDS", "BREAKS", "HOLDS", "HOLDS"),
            result.thresholds.map { it.outcome.name },
        )
    }

    @Test
    fun `a repo that publishes one half only, whose bars it keeps, is an ERROR until it publishes both, never a pass`() {
        val webOnly = assess("kotlin-service", FakeArtifacts(uploaded("coverage-summary.json" to summary(95, 80))))
        assertEquals(Verdict.ERROR, webOnly.verdict, webOnly.toString())
        assertEquals(
            listOf("UNMEASURED", "UNMEASURED", "HOLDS", "HOLDS", "HOLDS"),
            webOnly.thresholds.map { it.outcome.name },
        )
        val jvmOnly = assess("kotlin-service", FakeArtifacts(uploaded("kover/report.xml" to kover)))
        assertEquals(Verdict.ERROR, jvmOnly.verdict, jvmOnly.toString())
        assertEquals(
            listOf("HOLDS", "HOLDS", "UNMEASURED", "UNMEASURED", "HOLDS"),
            jvmOnly.thresholds.map { it.outcome.name },
        )
    }

    @Test
    fun `a repo that names the reports artifact but has none, or whose CI fails, is an ERROR with every bar unmeasured`() {
        val none = assess("kotlin-service", FakeArtifacts())
        assertEquals(Verdict.ERROR, none.verdict, none.toString())
        assertEquals(List(5) { "UNMEASURED" }, none.thresholds.map { it.outcome.name })
        assertEquals(Verdict.ERROR, assess("kotlin-service", FakeArtifacts(failure = "GitHub answered 503 for /x")).verdict)
    }

    @Test
    fun `a repo that publishes no reports is not applicable, and has no score`() {
        val result = assess("neglected")
        assertEquals(Verdict.NOT_APPLICABLE, result.verdict, result.toString())
        assertNull(result.score)
        assertEquals(List(5) { "NOT_APPLICABLE" }, result.thresholds.map { it.outcome.name })
    }
}
