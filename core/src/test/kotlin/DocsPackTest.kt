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
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(PackId("docs.v1")))
        return Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }.run(plan).results.single()
    }

    private fun measured(result: PackResult): Map<String, Map<String, Int>> =
        result.checks.associate { it.check.value to it.outcome.measurements.associate { m -> m.name to m.value.toInt() } }

    @Test
    fun `the pack is incubating and holds references to zero breaks and the always-loaded set to its budget`() {
        val pack = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), clock).pack(PackId("docs.v1"))!!
        assertEquals(PackStatus.INCUBATING, pack.status)
        assertEquals("docs", pack.dimension)
        assertEquals(listOf(DocReferences.ID, AlwaysLoadedDocs.ID), pack.checks)
        assertEquals(
            listOf(
                "doc-references.broken_refs <= 0",
                "always-loaded-docs.always_loaded_bytes <= 36000",
                "always-loaded-docs.missing_imports <= 0",
            ),
            pack.thresholds.map { "${it.measurement} <= ${it.bound.limit.toInt()}" },
        )
        assertEquals(emptyMap(), pack.appliesTo)
    }

    @Test
    fun `a repo with known flaws in its docs fails, and every flaw is counted`() {
        val result = assess("docs-drift")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(33, result.score)
        assertEquals(listOf(ThresholdOutcome.BREAKS, ThresholdOutcome.HOLDS, ThresholdOutcome.BREAKS), result.thresholds.map { it.outcome })
        assertEquals(
            mapOf(
                "doc-references" to mapOf(
                    "refs" to 13, "docs" to 5, "broken_links" to 1, "broken_paths" to 2, "broken_lines" to 1, "broken_refs" to 4,
                ),
                "always-loaded-docs" to mapOf(
                    "always_loaded_bytes" to 484, "always_loaded_files" to 2, "missing_imports" to 1, "nested_claude_md_bytes" to 96,
                ),
            ),
            measured(result),
        )
        assertEquals(
            listOf(
                ".claude/docs/layout.md:5: `src/main/kotlin/Gone.kt` names no file of the repo",
                ".claude/docs/testing.md:4: `src/main/kotlin/Main.kt:99`: the file has 3 lines",
                "README.md:4: the link docs/guide.md names no file of the repo",
                "web/CLAUDE.md:3: `src/Missing.tsx` names no file of the repo",
            ),
            result.checks.first().outcome.findings.map { it.toString() },
        )
        assertEquals(
            listOf("CLAUDE.md:9: import @.claude/docs/gone.md names no file of the repo"),
            result.checks.last().outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `a small repo whose docs are true passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(1, measured(result).getValue("doc-references").getValue("refs"))
        assertEquals(107, measured(result).getValue("always-loaded-docs").getValue("always_loaded_bytes"))
    }

    @Test
    fun `a repo with docs and no CLAUDE-md passes, with the finding that says so`() {
        val result = assess("docs-only")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(
            mapOf("always_loaded_bytes" to 0, "always_loaded_files" to 0, "missing_imports" to 0, "nested_claude_md_bytes" to 0),
            measured(result).getValue("always-loaded-docs"),
        )
        assertEquals(listOf("CLAUDE.md: the repo has no CLAUDE.md"), result.checks.last().outcome.findings.map { it.toString() })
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
