package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.ActionsUpdateGap
import ch.nokillswit.anubis.checks.BaseImageGap
import ch.nokillswit.anubis.checks.ComposeImageGap
import ch.nokillswit.anubis.checks.DependabotBumps
import ch.nokillswit.anubis.checks.GradleUpdateGap
import ch.nokillswit.anubis.checks.GradleWrapperGap
import ch.nokillswit.anubis.checks.NpmLockSync
import ch.nokillswit.anubis.checks.NpmUpdateGap
import ch.nokillswit.anubis.engine.Assessor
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

/** `deps.v2` as the engine runs it: the eight checks through the planner and the assessor, over the fixture repos. */
class DepsV2PackTest {
    private val v1 = PackId("deps.v1")
    private val v2 = PackId("deps.v2")

    private fun assess(fixture: String, pack: PackId = v2): PackResult {
        val repo = RepoRef.of("https://github.com/liveweird/$fixture")
        val plan = Planner(Goldens.catalog(fixture)).plan(listOf(repo), listOf(pack))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", GoldenAnswers.clock, workspace) { RunId("test-run") }.run(plan)
        return run.results.single()
    }

    private fun decided(result: PackResult): List<String> =
        result.thresholds.map { "${it.threshold}: ${it.outcome}" + (it.value?.let { value -> " at ${value.plain()}" } ?: "") }

    @Test
    fun `the pack is incubating, keeps deps-v1's checks and bars, and adds the wrapper's, the actions', the lock's and the images'`() {
        val catalog = Goldens.catalog("kotlin-service")
        val pack = catalog.pack(v2)!!
        assertEquals(PackStatus.INCUBATING, pack.status)
        assertEquals("dependencies", pack.dimension)
        assertEquals(
            listOf(
                GradleUpdateGap.ID, NpmUpdateGap.ID, DependabotBumps.ID, GradleWrapperGap.ID, ActionsUpdateGap.ID, NpmLockSync.ID,
                BaseImageGap.ID, ComposeImageGap.ID,
            ),
            pack.checks,
        )
        val first = catalog.pack(v1)!!
        assertEquals(first.thresholds.map { it.toString() }, pack.thresholds.map { it.toString() }.take(first.thresholds.size))
        assertEquals(
            listOf(
                "gradle-wrapper-gap.libyears <= 1", "actions-update-gap.libyears <= 1", "actions-update-gap.majors_behind <= 1",
                "npm-lock-sync.out_of_sync <= 0", "base-image-gap.libyears <= 1", "base-image-gap.unpinned <= 0",
                "compose-image-gap.libyears <= 1", "compose-image-gap.unpinned <= 0",
            ),
            pack.thresholds.drop(first.thresholds.size).map { it.toString() },
        )
        assertEquals(
            mapOf(
                GradleUpdateGap.ID to setOf(Trait.GRADLE), NpmUpdateGap.ID to setOf(Trait.NPM), GradleWrapperGap.ID to setOf(Trait.GRADLE),
                NpmLockSync.ID to setOf(Trait.NPM), BaseImageGap.ID to setOf(Trait.DOCKER), ComposeImageGap.ID to setOf(Trait.COMPOSE),
            ),
            pack.appliesTo,
        )
    }

    @Test
    fun `a repo that keeps its wrapper, its actions, its lockfile and its images fresh enough passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(
            listOf(
                "gradle-update-gap.libyears <= 3: HOLDS at 3", "gradle-update-gap.majors_behind <= 2: HOLDS at 0",
                "npm-update-gap.libyears <= 6: HOLDS at 2", "npm-update-gap.majors_behind <= 5: HOLDS at 1",
                "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 12", "gradle-wrapper-gap.libyears <= 1: HOLDS at 0.25",
                "actions-update-gap.libyears <= 1: HOLDS at 0.5", "actions-update-gap.majors_behind <= 1: HOLDS at 1",
                "npm-lock-sync.out_of_sync <= 0: HOLDS at 0", "base-image-gap.libyears <= 1: HOLDS at 0.28473648186173856",
                "base-image-gap.unpinned <= 0: HOLDS at 0", "compose-image-gap.libyears <= 1: HOLDS at 0.13689253935660506",
                "compose-image-gap.unpinned <= 0: HOLDS at 0",
            ),
            decided(result),
        )
    }

    @Test
    fun `a neglected repo breaks the wrapper, the actions, the lock and the image bars as well as the old ones`() {
        val result = assess("neglected")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf(
                "gradle-update-gap.libyears <= 3: BREAKS at 8", "gradle-update-gap.majors_behind <= 2: BREAKS at 3",
                "npm-update-gap.libyears <= 6: BREAKS at 9", "npm-update-gap.majors_behind <= 5: HOLDS at 2",
                "dependabot-bumps.oldest_bump_days <= 30: BREAKS at 45", "gradle-wrapper-gap.libyears <= 1: BREAKS at 3.25",
                "actions-update-gap.libyears <= 1: BREAKS at 7", "actions-update-gap.majors_behind <= 1: BREAKS at 3",
                "npm-lock-sync.out_of_sync <= 0: BREAKS at 1", "base-image-gap.libyears <= 1: BREAKS at 2.135523613963039",
                "base-image-gap.unpinned <= 0: BREAKS at 4", "compose-image-gap.libyears <= 1: BREAKS at 2.299794661190965",
                "compose-image-gap.unpinned <= 0: BREAKS at 3",
            ),
            decided(result),
        )
    }

    @Test
    fun `a repo with no wrapper, or no workflow, is an error, as nothing measured is never a pass, and no image file owes no image`() {
        val noWrapper = assess("kotlin-cli")
        assertEquals(Verdict.ERROR, noWrapper.verdict, noWrapper.toString())
        assertEquals(
            listOf(
                "gradle-update-gap.libyears <= 3: HOLDS at 0", "gradle-update-gap.majors_behind <= 2: HOLDS at 0",
                "npm-update-gap.libyears <= 6: NOT_APPLICABLE", "npm-update-gap.majors_behind <= 5: NOT_APPLICABLE",
                "dependabot-bumps.oldest_bump_days <= 30: HOLDS at 0", "gradle-wrapper-gap.libyears <= 1: UNMEASURED",
                "actions-update-gap.libyears <= 1: UNMEASURED", "actions-update-gap.majors_behind <= 1: UNMEASURED",
                "npm-lock-sync.out_of_sync <= 0: NOT_APPLICABLE", "base-image-gap.libyears <= 1: NOT_APPLICABLE",
                "base-image-gap.unpinned <= 0: NOT_APPLICABLE", "compose-image-gap.libyears <= 1: NOT_APPLICABLE",
                "compose-image-gap.unpinned <= 0: NOT_APPLICABLE",
            ),
            decided(noWrapper),
        )
        val noWorkflow = assess("docs-only")
        assertEquals(Verdict.ERROR, noWorkflow.verdict, noWorkflow.toString())
        assertEquals(
            listOf("actions-update-gap.libyears <= 1: UNMEASURED", "actions-update-gap.majors_behind <= 1: UNMEASURED"),
            decided(noWorkflow).filter { it.startsWith("actions-update-gap") },
        )
    }

    @Test
    fun `deps-v1 is decided as it was, whatever deps-v2 adds`() {
        val result = assess("kotlin-service", v1)
        assertEquals(Verdict.PASS, result.verdict)
        assertEquals(5, result.thresholds.size)
        assertEquals(listOf(GradleUpdateGap.ID, NpmUpdateGap.ID, DependabotBumps.ID), result.checks.map { it.check })
    }
}
