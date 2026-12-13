package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiJobTimes
import ch.nokillswit.anubis.checks.CiTestTimes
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

/**
 * `buildtime.v2` as the engine runs it: `buildtime.v1`'s `ci-job-times` and the `test-times` check through the planner and the
 * assessor, over the fixture repos and the artifacts of [GoldenAnswers] (the fixture's own, or the [CiArtifact] a test passes).
 */
class BuildTimeV2PackTest {
    private val v1 = PackId("buildtime.v1")
    private val v2 = PackId("buildtime.v2")

    private val kover =
        """<report><counter type="BRANCH" missed="4" covered="16"/><counter type="LINE" missed="6" covered="94"/></report>"""
    private val summary = """{"total":{"lines":{"total":100,"covered":95},"branches":{"total":100,"covered":80}}}"""

    private fun junit(seconds: String) =
        """<testsuite name="a.A" time="$seconds"><testcase name="t" time="$seconds"/></testsuite>"""

    private fun uploaded(vararg files: Pair<String, String>) = CiArtifact(
        FakeArtifacts.run(GoldenAnswers.now.minus(Duration.ofDays(2))),
        FakeArtifacts.zip(linkedMapOf(*files)),
    )

    private fun assess(fixture: String, artifacts: CiArtifacts, packs: List<PackId>): Map<PackId, PackResult> {
        val clients = testClients(
            GoldenAnswers.github(fixture), GoldenAnswers.maven(), GoldenAnswers.npm(), GoldenAnswers.images(), artifacts,
        )
        val repo = RepoRef.of("https://github.com/liveweird/$fixture")
        val plan = Planner(Catalog.builtIn(clients, GoldenAnswers.clock)).plan(listOf(repo), packs)
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.associateBy { it.pack }
    }

    private fun assessV2(fixture: String, artifacts: CiArtifacts = GoldenAnswers.artifacts(fixture)) =
        assess(fixture, artifacts, listOf(v2)).getValue(v2)

    private fun decided(result: PackResult): List<String> =
        result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }

    private fun outcomes(result: PackResult) = result.thresholds.map { it.outcome.name }

    private val jobLines = listOf(
        "ci-job-times.budget_declared >= 1: HOLDS at 1", "ci-job-times.jobs_p90_over_alarm <= 0: HOLDS at 0",
        "ci-job-times.timeout_use_pct <= 50: HOLDS at 1.3888888888888888", "ci-job-times.jobs_timeout_unknown <= 0: HOLDS at 0",
    )

    @Test
    fun `the pack is incubating, keeps buildtime-v1's bars, and holds the test times to the user's provisional bars`() {
        val catalog = Goldens.catalog("kotlin-service")
        val found = catalog.pack(v2)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("build-times", found.dimension)
        assertEquals(listOf(CiJobTimes.ID, CiTestTimes.ID), found.checks)
        val first = catalog.pack(v1)!!.thresholds.map { it.toString() }
        assertEquals(first, found.thresholds.map { it.toString() }.take(first.size))
        assertEquals(
            listOf("test-times.slowest_test_s <= 10", "test-times.tests_over_10s <= 0", "test-times.artifact_age_days <= 14"),
            found.thresholds.map { it.toString() }.drop(first.size),
        )
        assertEquals(mapOf(CiTestTimes.ID to setOf(Trait.CI_REPORTS)), found.appliesTo)
    }

    @Test
    fun `a repo whose tests are fast and whose jobs keep their bars passes`() {
        val result = assessV2("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(
            jobLines + listOf(
                "test-times.slowest_test_s <= 10: HOLDS at 0.75", "test-times.tests_over_10s <= 0: HOLDS at 0",
                "test-times.artifact_age_days <= 14: HOLDS at 2",
            ),
            decided(result),
        )
    }

    @Test
    fun `a repo with slow tests and slow jobs fails, and the slow tests are broken bars of their own`() {
        val result = assessV2("slow-ci")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf(
                "ci-job-times.budget_declared >= 1: HOLDS at 1", "ci-job-times.jobs_p90_over_alarm <= 0: BREAKS at 1",
                "ci-job-times.timeout_use_pct <= 50: BREAKS at 60", "ci-job-times.jobs_timeout_unknown <= 0: BREAKS at 1",
                "test-times.slowest_test_s <= 10: BREAKS at 42.5", "test-times.tests_over_10s <= 0: BREAKS at 3",
                "test-times.artifact_age_days <= 14: HOLDS at 2",
            ),
            decided(result),
        )
    }

    @Test
    fun `a test of 10 s keeps the bar and one of 10_001 s breaks it`() {
        val slow = assessV2("kotlin-service", FakeArtifacts(uploaded("TEST-a.A.xml" to junit("10.001"))))
        assertEquals(Verdict.FAIL, slow.verdict, slow.toString())
        assertEquals(List(4) { "HOLDS" } + listOf("BREAKS", "BREAKS", "HOLDS"), outcomes(slow))
        val ceiling = assessV2("kotlin-service", FakeArtifacts(uploaded("TEST-a.A.xml" to junit("10.000"))))
        assertEquals(Verdict.PASS, ceiling.verdict, ceiling.toString())
        assertEquals("test-times.slowest_test_s <= 10: HOLDS at 10", decided(ceiling)[4])
    }

    @Test
    fun `a repo whose reports hold no JUnit XML, no artifact or a failing CI is an ERROR, never a pass`() {
        val noJunit = assessV2("kotlin-service", FakeArtifacts(uploaded("coverage-summary.json" to summary)))
        assertEquals(Verdict.ERROR, noJunit.verdict, noJunit.toString())
        assertEquals(List(4) { "HOLDS" } + listOf("UNMEASURED", "UNMEASURED", "HOLDS"), outcomes(noJunit))
        listOf(FakeArtifacts(), FakeArtifacts(failure = "GitHub answered 503 for /x")).forEach {
            val result = assessV2("kotlin-service", it)
            assertEquals(Verdict.ERROR, result.verdict, result.toString())
            assertEquals(List(4) { "HOLDS" } + List(3) { "UNMEASURED" }, outcomes(result))
        }
    }

    @Test
    fun `a repo that publishes no reports is judged by buildtime-v1's bars alone, the test bars not applicable`() {
        val both = assess("neglected", GoldenAnswers.artifacts("neglected"), listOf(v1, v2))
        val one = both.getValue(v1)
        val two = both.getValue(v2)
        assertEquals(Verdict.FAIL, one.verdict, one.toString())
        assertEquals(one.verdict, two.verdict, two.toString())
        assertEquals(decided(one), decided(two).take(4))
        assertEquals(List(3) { "NOT_APPLICABLE" }, outcomes(two).drop(4))
    }

    @Test
    fun `tests-v1 and buildtime-v2 over one repo read its artifact once`() {
        val artifacts = FakeArtifacts(
            uploaded("kover/report.xml" to kover, "coverage-summary.json" to summary, "TEST-a.A.xml" to junit("0.5")),
            ci = "github-actions",
        )
        val both = assess("kotlin-service", artifacts, listOf(PackId("tests.v1"), v2))
        val tests = both.getValue(PackId("tests.v1"))
        val build = both.getValue(v2)
        assertEquals(Verdict.PASS, tests.verdict, tests.toString())
        assertEquals(Verdict.PASS, build.verdict, build.toString())
        assertEquals(
            listOf("recent https://github.com/liveweird/kotlin-service anubis-reports", "download run 7"),
            artifacts.asked,
        )
    }
}
