package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EvaluatorAndAssessorTest {
    private val repo = RepoRef.of("/src/a")
    private val noWorkspace = Workspace { error("no workspace is needed without appliesTo") }
    private val tests = pack("tests.v1", atLeast("coverage", "line_pct", 90.0), atMost("flakes", "flake_pct", 2.0))

    private fun result(check: String, vararg values: Pair<String, Double>, error: String? = null) =
        CheckResult(CheckId(check), CheckOutcome(values.map { (n, v) -> measurement(n, v) }, error = error), 1)

    @Test
    fun `every threshold holding is a PASS with a full score`() {
        val r = Evaluator.evaluate(repo, tests, listOf(result("coverage", "line_pct" to 95.0), result("flakes", "flake_pct" to 2.0)))
        assertEquals(Verdict.PASS, r.verdict)
        assertEquals(100, r.score)
        assertEquals(listOf(5.0, 0.0), r.thresholds.map { it.margin })
        assertEquals(listOf(CheckId("coverage"), CheckId("flakes")), r.checks.map { it.check })
    }

    @Test
    fun `one threshold breaking is a FAIL, and the score is the share that holds`() {
        val r = Evaluator.evaluate(repo, tests, listOf(result("coverage", "line_pct" to 80.0), result("flakes", "flake_pct" to 1.0)))
        assertEquals(Verdict.FAIL, r.verdict)
        assertEquals(50, r.score)
        assertEquals(listOf(ThresholdOutcome.BREAKS, ThresholdOutcome.HOLDS), r.thresholds.map { it.outcome })
    }

    @Test
    fun `a threshold that cannot be measured is an ERROR, never a FAIL`() {
        val failedCheck =
            Evaluator.evaluate(repo, tests, listOf(result("coverage", error = "no report"), result("flakes", "flake_pct" to 1.0)))
        assertEquals(Verdict.ERROR, failedCheck.verdict)
        assertEquals(50, failedCheck.score)
        val missingMeasurement = Evaluator.evaluate(repo, tests, listOf(result("coverage"), result("flakes", "flake_pct" to 1.0)))
        assertEquals(Verdict.ERROR, missingMeasurement.verdict)
    }

    @Test
    fun `a known failure outranks an error in the same pack`() {
        val r = Evaluator.evaluate(repo, tests, listOf(result("coverage", error = "no report"), result("flakes", "flake_pct" to 9.0)))
        assertEquals(Verdict.FAIL, r.verdict)
        assertEquals(0, r.score)
    }

    @Test
    fun `the score rounds down, so only a full pass scores 100`() {
        val three = pack("p.v1", atLeast("c", "a", 1.0), atLeast("c", "b", 1.0), atLeast("c", "d", 1.0))
        assertEquals(66, Evaluator.evaluate(repo, three, listOf(result("c", "a" to 1.0, "b" to 1.0, "d" to 0.0))).score)
        val many = pack("p.v1", *Array(200) { atLeast("c", "m$it", 1.0) })
        val oneShort = result("c", *Array(200) { "m$it" to if (it == 0) 0.0 else 1.0 })
        assertEquals(99, Evaluator.evaluate(repo, many, listOf(oneShort)).score)
    }

    @Test
    fun `the evaluator needs a result for every check of the pack`() {
        val onlyCoverage = listOf(result("coverage", "line_pct" to 95.0))
        val e = assertFailsWith<IllegalArgumentException> { Evaluator.evaluate(repo, tests, onlyCoverage) }
        assertEquals("no result for the checks of pack tests.v1: flakes", e.message)
    }

    @Test
    fun `a run measures each repo once per check and evaluates every pack over the results`() {
        val coverage = FakeCheck.measuring("coverage", "line_pct" to 95.0)
        val flakes = FakeCheck.measuring("flakes", "flake_pct" to 3.0)
        val strict = pack("strict.v1", atLeast("coverage", "line_pct", 99.0))
        val catalog = Catalog(listOf(tests, strict), listOf(coverage, flakes))
        val plan = Planner(catalog).plan(listOf(repo, RepoRef.of("/src/b")), listOf(PackId("tests.v1"), PackId("strict.v1")))
        val start = Instant.parse("2026-12-06T18:00:00Z")
        val clock = Clock.fixed(start, ZoneOffset.UTC)
        val run = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", clock, noWorkspace) { RunId("run-at-${it.epochSecond}") }.run(plan)

        assertEquals(RunId("run-at-${start.epochSecond}"), run.id)
        assertEquals("9.9.9", run.anubisVersion)
        assertEquals(start, run.startedAt)
        assertEquals(start, run.finishedAt)
        assertEquals(listOf("a tests.v1 FAIL", "a strict.v1 FAIL", "b tests.v1 FAIL", "b strict.v1 FAIL"), run.results.map {
            "${it.repo} ${it.pack} ${it.verdict}"
        })
        assertEquals(2, coverage.runs.get())
        assertEquals(2, flakes.runs.get())
    }

    @Test
    fun `a random run id is sortable by its UTC start and unique within the second`() {
        val at = Instant.parse("2026-12-06T18:01:02.999Z")
        val ids = (1..50).map { Assessor.randomRunId(at).value }.toSet()
        assertTrue(ids.all { Regex("^anubis-20261206T180102Z-[0-9a-f]{6}$").matches(it) }, ids.first())
        assertTrue(ids.size > 45, "run ids repeat too often: ${ids.size} of 50 distinct")
    }
}
