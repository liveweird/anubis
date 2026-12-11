package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.KotlinFunctions
import ch.nokillswit.anubis.checks.ScriptFunctions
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
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.DirectoryTree
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/** `complexity.v1` as the engine runs it: the two function checks through the planner and the assessor, over the fixture repos. */
class ComplexityPackTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC)
    private val pack = PackId("complexity.v1")

    private fun assess(fixture: String, baselines: Baselines = Baselines.NONE): PackResult {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val plan = Planner(catalog).plan(listOf(RepoRef.of("https://github.com/liveweird/$fixture")), listOf(pack))
        val workspace = Workspace { DirectoryTree(TestGit.fixture(fixture)) }
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, workspace) { RunId("test-run") }
        return assessor.run(plan, baselines).results.single()
    }

    private fun baseline(fixture: String, check: String, measurement: String, value: Double) = mapOf(
        BaselineKey(
            RepoRef.of("https://github.com/liveweird/$fixture").address,
            pack,
            MeasurementRef(if (check == "kotlin") KotlinFunctions.ID else ScriptFunctions.ID, measurement),
        ) to value,
    )

    @Test
    fun `the pack is incubating, bounds the functions' size and ratchets the long and complex ones`() {
        val catalog = Catalog.builtIn(FakeGitHub(), FakeMavenRepository(), FakeNpmRegistry(), FakeImageRegistry(), clock)
        val found = catalog.pack(pack)!!
        assertEquals(PackStatus.INCUBATING, found.status)
        assertEquals("complexity", found.dimension)
        assertEquals(listOf(KotlinFunctions.ID, ScriptFunctions.ID), found.checks)
        assertEquals(
            listOf(
                "kotlin-functions.long_functions ratchet", "kotlin-functions.complex_functions ratchet",
                "kotlin-functions.function_lines_p90 <= 30", "script-functions.long_functions ratchet",
                "script-functions.complex_functions ratchet", "script-functions.function_lines_p90 <= 30",
            ),
            found.thresholds.map { it.toString() },
        )
        assertEquals(mapOf(KotlinFunctions.ID to setOf(Trait.KOTLIN), ScriptFunctions.ID to setOf(Trait.TYPESCRIPT)), found.appliesTo)
    }

    @Test
    fun `a repo whose functions are long and branchy fails the bound on both languages, and every one is found`() {
        val result = assess("neglected")
        assertEquals(Verdict.FAIL, result.verdict, result.toString())
        assertEquals(
            listOf("HOLDS", "HOLDS", "BREAKS", "HOLDS", "HOLDS", "BREAKS"),
            result.thresholds.map { it.outcome.name },
        )
        assertEquals(
            listOf(
                "src/main/kotlin/Legacy.kt:3: fun importEverything: 108 lines (over 100)",
                "src/main/kotlin/Legacy.kt:3: fun importEverything: 36 decision points (over 25)",
                "web/src/legacy.ts:3: function classify: 56 decision points (over 50)",
            ),
            result.checks.flatMap { it.outcome.findings }.map { it.toString() },
        )
    }

    @Test
    fun `a repo with small functions passes, and the language it has not is not applicable`() {
        val result = assess("kotlin-cli")
        assertEquals(Verdict.PASS, result.verdict, result.toString())
        assertEquals(100, result.score)
        assertEquals(
            listOf(
                ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS, ThresholdOutcome.HOLDS, ThresholdOutcome.NOT_APPLICABLE,
                ThresholdOutcome.NOT_APPLICABLE, ThresholdOutcome.NOT_APPLICABLE,
            ),
            result.thresholds.map { it.outcome },
        )
        assertEquals(Verdict.PASS, assess("suppressed").verdict)
        assertEquals(Verdict.PASS, assess("kotlin-service").verdict)
    }

    @Test
    fun `a repo with no Kotlin and no TypeScript has nothing to judge`() {
        assertEquals(Verdict.NOT_APPLICABLE, assess("docs-only").verdict)
    }

    @Test
    fun `the long and the complex functions hold at the accepted baseline and break above it`() {
        val at = assess("neglected", Baselines.Known(baseline("neglected", "kotlin", "long_functions", 1.0)))
        assertEquals(ThresholdOutcome.HOLDS to 0.0, at.thresholds.first().outcome to at.thresholds.first().margin)
        val above = assess("neglected", Baselines.Known(baseline("neglected", "kotlin", "long_functions", 0.0)))
        assertEquals(ThresholdOutcome.BREAKS to -1.0, above.thresholds.first().outcome to above.thresholds.first().margin)
        val script = assess("neglected", Baselines.Known(baseline("neglected", "script", "complex_functions", 0.0)))
        assertEquals(ThresholdOutcome.BREAKS, script.thresholds[4].outcome)
    }
}
