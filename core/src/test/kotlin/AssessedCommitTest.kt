package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.WorkflowRun
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RepoUnreadable
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.report.JsonReport
import ch.nokillswit.anubis.report.TextReport
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.GitWorkspace
import ch.nokillswit.anubis.workspace.Workspace
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The commit a run assessed a repo at (`PackResult.commit`), and that naming it never opens a workspace. */
class AssessedCommitTest {
    private val tmp: Path = Files.createTempDirectory("anubis-commit")
    private val clock = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC)
    private val start = Instant.parse("2026-12-01T00:00:00Z")
    private val repo = RepoRef.of("https://github.com/liveweird/kotlin-service")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private val github = FakeGitHub(
        budgets = """{"budgets":{"ci":{"build":{"target":300,"alarm":600}}}}""",
        runs = mapOf("ci.yml" to listOf(WorkflowRun(1, start))),
        jobs = mapOf(1L to listOf(Job("build", "success", start, start.plusSeconds(200)))),
    )

    private class CountingWorkspace(private val inner: Workspace) : Workspace {
        val opens = AtomicInteger()

        override fun open(repo: RepoRef) = inner.open(repo).also { opens.incrementAndGet() }
    }

    private fun assess(workspace: Workspace, vararg packs: String): Run {
        val catalog = Catalog.builtIn(github, FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(repo), packs.map(::PackId))
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan)
    }

    /** The fixture repo as a remote git repository, fetched into a workspace the way a run does; its commit. */
    private fun gitSnapshot(): Pair<Workspace, String> {
        val remote = TestGit.copyFixture("kotlin-service", tmp.resolve("remote"))
        val commit = TestGit.commitAll(remote)
        val workspace = GitWorkspace(tmp.resolve("workspace"), Git.hermetic(protocols = "file"), clock) { "file://$remote" }
        return CountingWorkspace(workspace) to commit
    }

    @Test
    fun `a run over a git snapshot names the commit in every result of the repo, in the text and in the json report`() {
        val (workspace, commit) = gitSnapshot()
        val run = assess(workspace, "buildtime.v0", "buildtime.v1")
        assertEquals(listOf(commit, commit), run.results.map { it.commit })
        assertEquals(40, commit.length)

        val lines = TextReport.render(run).lines()
        assertTrue(lines.any { it.startsWith("kotlin-service @ ${commit.take(12)}  buildtime.v0  ") }, lines.toString())
        assertTrue(lines.any { it.startsWith("kotlin-service @ ${commit.take(12)}  buildtime.v1  ") }, lines.toString())
        assertFalse(TextReport.render(run).contains(commit), "only twelve characters are shown")

        val results = Json.parseToJsonElement(JsonReport.render(run)).jsonObject.getValue("results").jsonArray
        assertEquals(listOf(commit, commit), results.map { it.jsonObject.getValue("commit").jsonPrimitive.content })
    }

    @Test
    fun `a run of buildtime-v0 alone names no commit and never opens the workspace to learn one`() {
        val (git, _) = gitSnapshot()
        val workspace = git as CountingWorkspace
        val run = assess(workspace, "buildtime.v0")
        assertEquals(0, workspace.opens.get())
        assertNull(run.results.single().commit)
        assertTrue(TextReport.render(run).lines().any { it.startsWith("kotlin-service  buildtime.v0  ") }, TextReport.render(run))
        assertEquals(
            "null",
            Json.parseToJsonElement(JsonReport.render(run)).jsonObject.getValue("results").jsonArray.single().jsonObject
                .getValue("commit").toString(),
        )
    }

    @Test
    fun `a plain directory has no commit, and neither has a repo that could not be read`() {
        val directory = assess(CountingWorkspace { DirectoryTree(TestGit.fixture("kotlin-service")) }, "buildtime.v1")
        assertNull(directory.results.single().commit)
        val broken = assess({ throw RepoUnreadable("kotlin-service: git failed") }, "buildtime.v0", "buildtime.v1")
        assertEquals(listOf(null, null), broken.results.map { it.commit })
    }

    @Test
    fun `the lazy source tells the commit it opened and never opens the workspace to tell it`() {
        val (workspace, commit) = gitSnapshot()
        val counting = workspace as CountingWorkspace
        val source = LazyRepoSource(counting, repo)
        assertNull(source.openedCommit)
        assertEquals(0, counting.opens.get())
        source.tree
        assertEquals(commit, source.openedCommit)
        assertEquals(commit, source.openedCommit)
        assertEquals(1, counting.opens.get())
        val unreadable = LazyRepoSource({ throw RepoUnreadable("gone") }, repo)
        runCatching { unreadable.tree }
        assertNull(unreadable.openedCommit)
    }
}
