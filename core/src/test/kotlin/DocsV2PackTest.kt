package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.AgentsMd
import ch.nokillswit.anubis.checks.AlwaysLoadedDocs
import ch.nokillswit.anubis.checks.DocReferences
import ch.nokillswit.anubis.checks.DocTargets
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** `docs.v2` as the engine runs it: docs.v1's two checks and the two new ones through the planner and the assessor, over the fixtures. */
class DocsV2PackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-09T12:00:00Z"), ZoneOffset.UTC)
    private val pack = PackId("docs.v2")

    private fun assess(fixture: String, baselines: Baselines = Baselines.NONE): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(pack))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }
        return assessor.run(plan, baselines).results.single()
    }

    private fun namesBaseline(fixture: String, value: Double) = Baselines.Known(
        mapOf(
            BaselineKey(
                RepoRef.of("https://github.com/liveweird/$fixture").address,
                pack,
                MeasurementRef(DocTargets.ID, "unresolved_names"),
            ) to value,
        ),
    )

    @Test
    fun `the pack is available, keeps docs-v1's bars and adds those of the anchors, the names and AGENTS-md`() {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val found = catalog.pack(pack)!!
        assertEquals(PackStatus.AVAILABLE, found.status)
        assertEquals("docs", found.dimension)
        assertEquals(listOf(DocReferences.ID, AlwaysLoadedDocs.ID, DocTargets.ID, AgentsMd.ID), found.checks)
        assertEquals(
            listOf(
                "doc-references.broken_refs <= 0", "always-loaded-docs.always_loaded_bytes <= 36000",
                "always-loaded-docs.missing_imports <= 0", "doc-targets.broken_anchors <= 0", "doc-targets.unresolved_names ratchet",
                "agents-md.agents_md_bytes <= 32768",
            ),
            found.thresholds.map { it.toString() },
        )
        assertEquals(emptyMap(), found.appliesTo)
        assertEquals(PackStatus.AVAILABLE, catalog.pack(PackId("docs.v1"))!!.status)
    }

    @Test
    fun `a repo whose anchors broke and whose AGENTS-md is over the bar fails on those two, and every one is found`() {
        val result = assess("docs-stale")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf("HOLDS", "HOLDS", "HOLDS", "BREAKS", "HOLDS", "BREAKS"),
            result.thresholds.map { it.outcome.name },
        )
        assertEquals(
            listOf(
                "README.md:8: the link #usage-2 names no heading of this document",
                "README.md:20: the link docs/guide.md#command-options names no heading of docs/guide.md",
                "README.md:12: `Gone.kt` names no file of the repo",
                "README.md:12: `src/gone/` names no directory of the repo",
            ),
            result.checks.single { it.check == DocTargets.ID }.outcome.findings.map { it.toString() },
        )
        assertEquals(36_135.0, result.thresholds.last().value)
    }

    @Test
    fun `a repo whose docs are true and whose AGENTS-md is absent passes`() {
        val result = assess("kotlin-service")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(List(6) { ThresholdOutcome.HOLDS }, result.thresholds.map { it.outcome })
        assertEquals(Verdict.PASS, assess("docs-only").verdict)
    }

    @Test
    fun `the names no file has hold at the accepted baseline and break above it`() {
        val at = assess("docs-stale", namesBaseline("docs-stale", 1.0))
        assertEquals(ThresholdOutcome.HOLDS to 0.0, at.thresholds[4].outcome to at.thresholds[4].margin)
        val above = assess("docs-stale", namesBaseline("docs-stale", 0.0))
        assertEquals(ThresholdOutcome.BREAKS to -1.0, above.thresholds[4].outcome to above.thresholds[4].margin)
        assertEquals(Verdict.FAIL, above.verdict)
    }
}
