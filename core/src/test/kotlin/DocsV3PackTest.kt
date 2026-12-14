package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.AgentsMd
import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
import ch.nokillswit.anubis.checks.DocPaths
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.DocTargets
import ch.nokillswit.anubis.checks.NamedTargets
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.git.Git
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.MeasurementRef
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
import kotlin.test.assertTrue

/** `docs.v3` as the engine runs it: docs.v2's bars, measured by `doc-paths` and `doc-names`, over the fixtures. */
class DocsV3PackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-14T12:00:00Z"), ZoneOffset.UTC)
    private val v3 = PackId("docs.v3")

    private fun assess(
        fixture: String,
        pack: PackId = v3,
        baselines: Baselines = Baselines.NONE,
        workspace: Workspace? = null,
    ): PackResult {
        val catalog = Catalog.builtIn(testClients(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(pack))
        val where = workspace ?: Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, where) { RunId("test-run") }
        return assessor.run(plan, baselines).results.single()
    }

    private fun namesBaseline(fixture: String, value: Double) = Baselines.Known(
        mapOf(
            BaselineKey(
                RepoRef.of("https://github.com/liveweird/$fixture").address,
                v3,
                MeasurementRef(NamedTargets.ID, "unresolved_names"),
            ) to value,
        ),
    )

    private fun measured(check: String, repo: String): Map<String, Int> =
        Goldens.measure(GoldenPair(check, repo)).measurements.associate { it.name to it.value.toInt() }

    @Test
    fun `the pack is incubating, of docs, and holds docs-v2's bars under the two new checks`() {
        val found = Catalog.builtIn(testClients(), clock).pack(v3)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("docs", found.dimension)
        assertEquals(listOf(DocPaths.ID, AlwaysLoadedDocs.ID, NamedTargets.ID, AgentsMd.ID), found.checks)
        assertEquals(
            listOf(
                "doc-paths.broken_refs <= 0", "always-loaded-docs.always_loaded_bytes <= 36000",
                "always-loaded-docs.missing_imports <= 0", "doc-names.broken_anchors <= 0", "doc-names.unresolved_names ratchet",
                "agents-md.agents_md_bytes <= 32768",
            ),
            found.thresholds.map { it.toString() },
        )
        assertEquals(emptyMap(), found.appliesTo)
    }

    @Test
    fun `a repo whose docs name outputs git ignores fails on the references that are really broken, at 4 where docs-v2 says 8`() {
        val result = assess("docs-outputs")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf("BREAKS", "HOLDS", "HOLDS", "HOLDS", "HOLDS", "HOLDS"),
            result.thresholds.map { it.outcome.name },
        )
        assertEquals(4.0, result.thresholds.first().value)
        val old = assess("docs-outputs", PackId("docs.v2"))
        assertEquals(8.0, old.thresholds.first().value)
    }

    @Test
    fun `a repo whose anchors broke and whose AGENTS-md is over the bar fails on those two, as under docs-v2`() {
        val result = assess("docs-stale")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(listOf("HOLDS", "HOLDS", "HOLDS", "BREAKS", "HOLDS", "BREAKS"), result.thresholds.map { it.outcome.name })
        assertEquals(36_135.0, result.thresholds.last().value)
    }

    @Test
    fun `a repo whose docs are true passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(List(6) { ThresholdOutcome.HOLDS }, result.thresholds.map { it.outcome })
    }

    @Test
    fun `the names no file has hold at the accepted baseline and break above it`() {
        val at = assess("docs-outputs", baselines = namesBaseline("docs-outputs", 2.0))
        assertEquals(ThresholdOutcome.HOLDS to 0.0, at.thresholds[4].outcome to at.thresholds[4].margin)
        val above = assess("docs-outputs", baselines = namesBaseline("docs-outputs", 1.0))
        assertEquals(ThresholdOutcome.BREAKS to -1.0, above.thresholds[4].outcome to above.thresholds[4].margin)
    }

    @Test
    fun `docs-v2 and docs-v3 decide every fixture repo but docs-outputs alike, threshold by threshold`() {
        for (repo in Goldens.repos() - "docs-outputs") {
            val old = assess(repo, PackId("docs.v2"))
            val new = assess(repo)
            assertEquals(old.verdict, new.verdict, repo)
            assertEquals(old.score, new.score, repo)
            assertEquals(old.thresholds.map { it.outcome to it.value }, new.thresholds.map { it.outcome to it.value }, repo)
        }
    }

    @Test
    fun `the new checks differ from the old ones by what they excuse, on every fixture repo`() {
        for (repo in Goldens.repos()) {
            val refs = measured("doc-references", repo)
            val paths = measured("doc-paths", repo)
            for (name in listOf("refs", "docs", "broken_links", "broken_lines")) {
                assertEquals(refs.getValue(name), paths.getValue(name), "$repo $name")
            }
            val excused = paths.getValue("ignored_refs") + paths.getValue("pattern_refs")
            assertEquals(excused, refs.getValue("broken_paths") - paths.getValue("broken_paths"), repo)
            val targets = measured("doc-targets", repo)
            val names = measured("doc-names", repo)
            for (name in listOf("anchors", "broken_anchors", "dirs")) {
                assertEquals(targets.getValue(name), names.getValue(name), "$repo $name")
            }
            assertEquals(names.getValue("ignored_dirs"), targets.getValue("missing_dirs") - names.getValue("missing_dirs"), repo)
            assertTrue(names.getValue("names") >= targets.getValue("names"), repo)
        }
    }

    @Test
    fun `the old checks never read a gitignore`() {
        val files = mapOf(
            ".gitignore" to "coverage\n", "web/.gitignore" to "dist\n", "web/App.tsx" to "x",
            "README.md" to "`web/coverage/x.json` `web/dist` `format-N.json` `web/App.tsx`",
        )
        val repo = RepoRef.of("https://github.com/liveweird/docs")
        for (check in listOf(DocReferences(), DocTargets())) {
            val tree = MemoryTree(files)
            check.run(CheckContext(repo, LazyRepoSource(FakeWorkspace(mapOf(repo.name to tree)), repo)))
            assertEquals(1, tree.reads, "${check.id}: the one document")
        }
    }

    @Test
    fun `a commit and its directory measure the same, and two runs are equal`() {
        val dir = TestGit.copyFixture("docs-outputs", Files.createTempDirectory("anubis-docs-outputs"))
        try {
            val commit = TestGit.commitAll(dir)
            val fromCommit = assess("docs-outputs", workspace = Workspace { GitTree(Git.hermetic(), dir, commit) })
            val fromDirectory = assess("docs-outputs")
            assertEquals(fromDirectory.checks.map { it.outcome }, fromCommit.checks.map { it.outcome })
            assertEquals(fromDirectory.checks.map { it.outcome }, assess("docs-outputs").checks.map { it.outcome })
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
