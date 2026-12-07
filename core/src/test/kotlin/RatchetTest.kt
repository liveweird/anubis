package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RatchetTest {
    private val repo = RepoRef.of("/src/a")
    private val other = RepoRef.of("/src/b")
    private val ratcheted = pack("conv.v1", ratchet("suppressions", "count"))

    private fun key(repo: RepoRef = this.repo, pack: String = "conv.v1", name: String = "count") =
        BaselineKey(repo.address, PackId(pack), MeasurementRef(CheckId("suppressions"), name))

    private fun known(value: Double, repo: RepoRef = this.repo, pack: String = "conv.v1") =
        Baselines.Known(mapOf(key(repo, pack) to value))

    private fun measured(value: Double, direction: Direction = Direction.LOWER_IS_BETTER) =
        CheckResult(CheckId("suppressions"), CheckOutcome(listOf(measurement("count", value, direction))), 1)

    private fun evaluate(value: Double, baselines: Baselines, direction: Direction = Direction.LOWER_IS_BETTER) =
        Evaluator.evaluate(repo, ratcheted, listOf(measured(value, direction)), baselines = baselines).thresholds.single()

    @Test
    fun `a measurement that is better when lower holds at its baseline and breaks above it, with the margin`() {
        assertEquals(ThresholdOutcome.HOLDS, evaluate(10.0, known(12.0)).outcome)
        assertEquals(2.0, evaluate(10.0, known(12.0)).margin)
        assertEquals(ThresholdOutcome.HOLDS, evaluate(12.0, known(12.0)).outcome)
        assertEquals(0.0, evaluate(12.0, known(12.0)).margin)
        val worse = evaluate(13.0, known(12.0))
        assertEquals(ThresholdOutcome.BREAKS, worse.outcome)
        assertEquals(-1.0, worse.margin)
        assertEquals(12.0, worse.baseline)
        assertEquals(Bound.AtMost(12.0), worse.limit)
    }

    @Test
    fun `a measurement that is better when higher holds at its baseline and breaks below it, with the margin`() {
        val higher = Direction.HIGHER_IS_BETTER
        assertEquals(ThresholdOutcome.HOLDS, evaluate(95.0, known(90.0), higher).outcome)
        assertEquals(5.0, evaluate(95.0, known(90.0), higher).margin)
        assertEquals(ThresholdOutcome.HOLDS, evaluate(90.0, known(90.0), higher).outcome)
        val worse = evaluate(89.5, known(90.0), higher)
        assertEquals(ThresholdOutcome.BREAKS, worse.outcome)
        assertEquals(-0.5, worse.margin)
        assertEquals(Bound.AtLeast(90.0), worse.limit)
    }

    @Test
    fun `a ratchet without a baseline yet holds, whatever the value, and says so`() {
        val first = Evaluator.evaluate(repo, ratcheted, listOf(measured(99.0)))
        assertEquals(Verdict.PASS, first.verdict)
        assertEquals(100, first.score)
        val result = first.thresholds.single()
        assertEquals(ThresholdOutcome.HOLDS, result.outcome)
        assertNull(result.limit)
        assertNull(result.margin)
        assertNull(result.baseline)
        assertEquals("ratchet", Bound.Ratchet.toString())
        assertEquals(Bound.Kind.RATCHET, Bound.Ratchet.kind)
    }

    @Test
    fun `a baseline of another repo or another pack version is not used`() {
        assertNull(evaluate(99.0, known(1.0, repo = other)).limit)
        assertNull(evaluate(99.0, known(1.0, pack = "conv.v2")).limit)
        assertEquals(ThresholdOutcome.BREAKS, evaluate(99.0, known(1.0)).outcome)
    }

    @Test
    fun `a ratchet that cannot be measured is unmeasured, baseline or not, and the pack is an ERROR`() {
        val failed = CheckResult(CheckId("suppressions"), CheckOutcome.failed("no source"), 1)
        val noBaseline = Evaluator.evaluate(repo, ratcheted, listOf(failed))
        assertEquals(ThresholdOutcome.UNMEASURED, noBaseline.thresholds.single().outcome)
        assertEquals(Verdict.ERROR, noBaseline.verdict)
        val withBaseline = Evaluator.evaluate(repo, ratcheted, listOf(failed), baselines = known(3.0))
        assertEquals(ThresholdOutcome.UNMEASURED, withBaseline.thresholds.single().outcome)
        assertNull(withBaseline.thresholds.single().limit)
        assertEquals(Verdict.ERROR, withBaseline.verdict)
    }

    @Test
    fun `baselines that could not be read leave every ratchet unmeasured, and a break elsewhere is still a FAIL`() {
        val unreadable = Baselines.Unreadable("the store is down")
        val only = evaluate(5.0, unreadable)
        assertEquals(ThresholdOutcome.UNMEASURED, only.outcome)
        assertEquals("the store is down", only.unreadable)
        assertNull(only.limit)
        assertEquals(Verdict.ERROR, Evaluator.evaluate(repo, ratcheted, listOf(measured(5.0)), baselines = unreadable).verdict)

        val mixed = pack("mixed.v1", ratchet("suppressions", "count"), atMost("suppressions", "unjustified", 0.0))
        val both = CheckResult(
            CheckId("suppressions"),
            CheckOutcome(listOf(measurement("count", 5.0, Direction.LOWER_IS_BETTER), measurement("unjustified", 2.0))),
            1,
        )
        val result = Evaluator.evaluate(repo, mixed, listOf(both), baselines = unreadable)
        assertEquals(listOf(ThresholdOutcome.UNMEASURED, ThresholdOutcome.BREAKS), result.thresholds.map { it.outcome })
        assertEquals(Verdict.FAIL, result.verdict)
        assertEquals(0, result.score)
    }

    @Test
    fun `a pack may ratchet a measurement once, beside a bound of its own on it`() {
        val beside = pack("beside.v1", ratchet("suppressions", "count"), atMost("suppressions", "count", 50.0))
        assertEquals(2, beside.thresholds.size)
        val e = assertFailsWith<IllegalArgumentException> {
            pack("twice.v1", ratchet("suppressions", "count"), ratchet("suppressions", "count"), ratchet("suppressions", "other"))
        }
        assertEquals("pack twice.v1 ratchets a measurement twice: suppressions.count", e.message)
    }

    @Test
    fun `a plan lists the baseline of every ratchet of every pack over every repo`() {
        val fixed = pack("fixed.v1", atMost("suppressions", "unjustified", 0.0))
        val catalog = Catalog(listOf(ratcheted, fixed), listOf(FakeCheck.measuring("suppressions", "count" to 1.0, "unjustified" to 0.0)))
        val plan = Planner(catalog).plan(listOf(repo, other), listOf(PackId("conv.v1"), PackId("fixed.v1")))
        assertEquals(setOf(key(repo), key(other)), plan.ratchets)
        assertEquals(emptySet(), Planner(catalog).plan(listOf(repo), listOf(PackId("fixed.v1"))).ratchets)
    }

    @Test
    fun `a run judges its ratchets against the baselines it is given, and holds without any`() {
        val check = FakeCheck("suppressions", measures = setOf("count")) {
            CheckOutcome(listOf(measurement("count", 7.0, Direction.LOWER_IS_BETTER)))
        }
        val plan = Planner(Catalog(listOf(ratcheted), listOf(check))).plan(listOf(repo, other), listOf(PackId("conv.v1")))
        val assessor = Assessor(CheckRuntime(Duration.ofSeconds(5)), "9.9.9", workspace = Workspace { error("no workspace is needed") }) {
            RunId("ratchet-run")
        }
        val judged = assessor.run(plan, Baselines.Known(mapOf(key(repo) to 5.0, key(other) to 8.0)))
        assertEquals(listOf(Verdict.FAIL, Verdict.PASS), judged.results.map { it.verdict })
        assertEquals(listOf(5.0, 8.0), judged.results.map { it.thresholds.single().baseline })
        assertEquals(listOf(Verdict.PASS, Verdict.PASS), assessor.run(plan).results.map { it.verdict })
        assertEquals(listOf(Verdict.ERROR, Verdict.ERROR), assessor.run(plan, Baselines.Unreadable("no store")).results.map { it.verdict })
        assertEquals(Baselines.Known(emptyMap()), Baselines.NONE)
    }

    @Test
    fun `a ratchet becomes the bound its baseline makes, whichever way the measurement is better`() {
        assertEquals(Bound.AtMost(3.0), Bound.Ratchet.against(3.0, Direction.LOWER_IS_BETTER))
        assertEquals(Bound.AtLeast(3.0), Bound.Ratchet.against(3.0, Direction.HIGHER_IS_BETTER))
    }
}
