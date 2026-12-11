package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** `deps.v1` as the engine runs it: the three checks through the planner and the assessor, over the fixture repos. */
class DepsPackTest {
    private val now = GoldenAnswers.now
    private val clock = GoldenAnswers.clock
    private val maven = GoldenAnswers.maven()
    private val npm = GoldenAnswers.npm()

    private fun repo(name: String) = RepoRef.of("https://github.com/liveweird/$name")

    private fun assess(fixture: String, pulls: List<PullRequest> = emptyList()): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(pulls = pulls), maven, npm, FakeImageRegistry(), clock)
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val plan = Planner(catalog).plan(listOf(repo(fixture)), listOf(PackId("deps.v1")))
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.single()
    }

    @Test
    fun `the pack is available, so a rule may adopt it, and lists the three checks`() {
        val pack = Catalog.builtIn(FakeGitHub(), maven, npm, FakeImageRegistry(), clock).pack(PackId("deps.v1"))!!
        assertEquals(PackStatus.AVAILABLE, pack.status)
        assertEquals("dependencies", pack.dimension)
        assertEquals(listOf("gradle-update-gap", "npm-update-gap", "dependabot-bumps"), pack.checks.map { it.value })
        assertEquals(
            listOf("gradle-update-gap.libyears <= 3", "gradle-update-gap.majors_behind <= 2", "npm-update-gap.libyears <= 6"),
            pack.thresholds.take(3).map { "${it.measurement} <= ${it.limit().toInt()}" },
        )
    }

    @Test
    fun `a repo with gradle and npm is measured by all three checks, and passes within the provisional thresholds`() {
        val result = assess("kotlin-service", listOf(PullRequest(7, "Bump vite", now.minus(Duration.ofDays(12)))))
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(List(5) { ThresholdOutcome.HOLDS }, result.thresholds.map { it.outcome })
        assertEquals(listOf(GradleUpdateGap.ID, NpmUpdateGap.ID, DependabotBumps.ID), result.checks.map { it.check })
        assertEquals(emptyMap(), result.notApplicable)
    }

    @Test
    fun `a repo without npm has the npm thresholds not applicable, and one with neither has only the bump threshold`() {
        val gradleOnly = assess("kotlin-cli")
        val checks = gradleOnly.checks.map { it.check }
        assertEquals(listOf(GradleUpdateGap.ID, DependabotBumps.ID), checks)
        assertEquals(mapOf(NpmUpdateGap.ID to "needs npm"), gradleOnly.notApplicable)
        // The fixture's clikt is not in the fake Central: unresolved, which is no breach.
        assertEquals(
            listOf(ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS, ThresholdOutcome.NOT_APPLICABLE, ThresholdOutcome.NOT_APPLICABLE) +
                ThresholdOutcome.HOLDS,
            gradleOnly.thresholds.map { it.outcome },
        )

        val docsOnly = assess("docs-only")
        assertEquals(listOf(DependabotBumps.ID), docsOnly.checks.map { it.check })
        assertEquals(setOf(GradleUpdateGap.ID, NpmUpdateGap.ID), docsOnly.notApplicable.keys)
        assertEquals(Verdict.PASS, docsOnly.verdict)
        assertEquals(
            List(4) { ThresholdOutcome.NOT_APPLICABLE } + ThresholdOutcome.HOLDS,
            docsOnly.thresholds.map { it.outcome },
        )
    }

    @Test
    fun `two runs over the same repo and the same answers measure the same`() {
        val pulls = listOf(PullRequest(7, "Bump vite", now.minus(Duration.ofDays(3))))
        fun measurements() = assess("kotlin-service", pulls).checks.map { it.outcome }
        assertEquals(measurements(), measurements())
    }
}
