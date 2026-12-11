package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.GitTree
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** `docs.v1` as the engine runs it: the two checks through the planner and the assessor, over the fixture repos. */
class DocsPackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC)

    private fun assess(fixture: String, workspace: Workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(PackId("docs.v1")))
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan).results.single()
    }

    @Test
    fun `the pack is available and holds references to zero breaks and the always-loaded set to its budget`() {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val pack = catalog.pack(PackId("docs.v1"))!!
        assertEquals(PackStatus.AVAILABLE, pack.status)
        assertEquals("docs", pack.dimension)
        assertEquals(listOf(DocReferences.ID, AlwaysLoadedDocs.ID), pack.checks)
        assertEquals(
            listOf(
                "doc-references.broken_refs <= 0",
                "always-loaded-docs.always_loaded_bytes <= 36000",
                "always-loaded-docs.missing_imports <= 0",
            ),
            pack.thresholds.map { "${it.measurement} <= ${it.limit().toInt()}" },
        )
        assertEquals(emptyMap(), pack.appliesTo)
    }

    @Test
    fun `a repo with known flaws in its docs fails`() {
        val result = assess("docs-drift")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(33, result.score)
        assertEquals(listOf(ThresholdOutcome.BREAKS, ThresholdOutcome.HOLDS, ThresholdOutcome.BREAKS), result.thresholds.map { it.outcome })
    }

    @Test
    fun `a small repo whose docs are true passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
    }

    @Test
    fun `a repo with docs and no CLAUDE-md passes`() {
        val result = assess("docs-only")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
    }

    @Test
    fun `a commit and its directory measure the same, and two runs are equal`() {
        val dir = TestGit.copyFixture("docs-drift", Files.createTempDirectory("anubis-docs-drift"))
        val commit = TestGit.commitAll(dir)
        val fromCommit = assess("docs-drift", Workspace { GitTree(Git.hermetic(), dir, commit) })
        val fromDirectory = assess("docs-drift")
        assertEquals(fromDirectory.checks.map { it.outcome }, fromCommit.checks.map { it.outcome })
        assertEquals(fromDirectory.checks.map { it.outcome }, assess("docs-drift").checks.map { it.outcome })
    }
}
