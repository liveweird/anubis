package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.Suppressions
import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.git.Git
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
import ch.nokillswit.anubis.workspace.GitTree
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** `conventions.v1` as the engine runs it: the suppressions check through the planner and the assessor, over the fixture repos. */
class ConventionsPackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-07T12:00:00Z"), ZoneOffset.UTC)

    private fun assess(
        fixture: String,
        workspace: Workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) },
        baselines: Baselines = Baselines.NONE,
    ): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(PackId("conventions.v1")))
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }
        return assessor.run(plan, baselines).results.single()
    }

    private fun countBaseline(fixture: String, value: Double) = Baselines.Known(
        mapOf(
            BaselineKey(
                RepoRef.of("https://github.com/liveweird/$fixture").address,
                PackId("conventions.v1"),
                MeasurementRef(Suppressions.ID, "count"),
            ) to value,
        ),
    )

    @Test
    fun `the suppression count holds at or below the repo's baseline and breaks above it`() {
        val at = assess("suppressed", baselines = countBaseline("suppressed", 12.0)).thresholds.last()
        assertEquals(ThresholdOutcome.HOLDS to 0.0, at.outcome to at.margin)
        val above = assess("suppressed", baselines = countBaseline("suppressed", 11.0)).thresholds.last()
        assertEquals(ThresholdOutcome.BREAKS to -1.0, above.outcome to above.margin)
        val clean = assess("kotlin-cli", baselines = countBaseline("kotlin-cli", 2.0))
        assertEquals(Verdict.PASS, clean.verdict)
        assertEquals(listOf(ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS), clean.thresholds.map { it.outcome })
    }

    private fun measured(result: PackResult): Map<String, Int> =
        result.checks.single().outcome.measurements.associate { it.name to it.value.toInt() }

    private fun zeros(sourceFiles: Int) = mapOf(
        "count" to 0, "unjustified" to 0, "kotlin_suppress" to 0, "eslint_disable" to 0, "ts_directive" to 0, "source_files" to sourceFiles,
    )

    @Test
    fun `the pack is incubating, holds the suppressions without a reason to zero, and ratchets their count`() {
        val pack = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), clock).pack(PackId("conventions.v1"))!!
        assertEquals(PackStatus.INCUBATING, pack.status)
        assertEquals("conventions", pack.dimension)
        assertEquals(listOf(Suppressions.ID), pack.checks)
        assertEquals(listOf("suppressions.unjustified <= 0", "suppressions.count ratchet"), pack.thresholds.map { it.toString() })
        assertEquals(emptyMap(), pack.appliesTo)
    }

    @Test
    fun `a repo with suppressions that say nothing fails, and every one is counted and found`() {
        val result = assess("suppressed")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(listOf(ThresholdOutcome.BREAKS, ThresholdOutcome.HOLDS), result.thresholds.map { it.outcome })
        assertEquals(
            mapOf(
                "count" to 12, "unjustified" to 6, "kotlin_suppress" to 6, "eslint_disable" to 4, "ts_directive" to 2,
                "source_files" to 5,
            ),
            measured(result),
        )
        assertEquals(
            listOf(
                "src/main/kotlin/Service.kt:1: @file:Suppress(\"MagicNumber\") has no comment that says why",
                "src/main/kotlin/Service.kt:24: @Suppress(\"LongParameterList\") has no comment that says why",
                "src/test/kotlin/ServiceTest.kt:4: @Suppress(\"UNCHECKED_CAST\") has no comment that says why",
                "web/src/App.tsx:15: eslint-disable-next-line react-hooks/exhaustive-deps has no comment that says why",
                "web/src/App.tsx:20: @ts-ignore has no comment that says why",
                "web/src/App.tsx:24: eslint-disable-next-line jsx-a11y/no-autofocus has no comment that says why",
            ),
            result.checks.single().outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `a small Kotlin repo without any suppression passes`() {
        val result = assess("kotlin-cli")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(zeros(sourceFiles = 3), measured(result))
        assertEquals(emptyList(), result.checks.single().outcome.findings)
    }

    @Test
    fun `a repo with no source passes, with the finding that says so`() {
        val result = assess("docs-only")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(zeros(sourceFiles = 0), measured(result))
        assertEquals(
            listOf(".: the repo has no Kotlin, TypeScript or JavaScript source of its own"),
            result.checks.single().outcome.findings.map { it.toString() },
        )
    }

    @Test
    fun `a commit and its directory measure the same, and two runs are equal`() {
        val dir = TestGit.copyFixture("suppressed", Files.createTempDirectory("anubis-suppressed"))
        val commit = TestGit.commitAll(dir)
        val fromCommit = assess("suppressed", Workspace { GitTree(Git.hermetic(), dir, commit) })
        val fromDirectory = assess("suppressed")
        assertEquals(fromDirectory.checks.map { it.outcome }, fromCommit.checks.map { it.outcome })
        assertEquals(fromDirectory.checks.map { it.outcome }, assess("suppressed").checks.map { it.outcome })
    }
}
