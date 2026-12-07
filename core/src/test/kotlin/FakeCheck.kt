package ch.nokillswit.anubis

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import java.util.concurrent.atomic.AtomicInteger

/** A check whose behaviour the test decides; it counts its runs. */
class FakeCheck(
    id: String,
    override val measures: Set<String> = emptySet(),
    private val behaviour: (CheckContext) -> CheckOutcome,
) : Check {
    override val id = CheckId(id)
    override val kind = CheckKind.SCRIPT
    val runs = AtomicInteger()

    override fun run(context: CheckContext): CheckOutcome {
        runs.incrementAndGet()
        return behaviour(context)
    }

    companion object {
        /** A check that always yields these measurements. */
        fun measuring(id: String, vararg values: Pair<String, Double>) =
            FakeCheck(id, values.map { it.first }.toSet()) { CheckOutcome(values.map { (name, value) -> measurement(name, value) }) }
    }
}

fun measurement(name: String, value: Double, direction: Direction = Direction.HIGHER_IS_BETTER) =
    Measurement(name, value, "count", direction)

fun atLeast(check: String, name: String, min: Double) = Threshold(MeasurementRef(CheckId(check), name), Bound.AtLeast(min))

fun atMost(check: String, name: String, max: Double) = Threshold(MeasurementRef(CheckId(check), name), Bound.AtMost(max))

/** A threshold that holds a measurement to its repo's accepted baseline (M2-2). */
fun ratchet(check: String, name: String) = Threshold(MeasurementRef(CheckId(check), name), Bound.Ratchet)

/** The value of a threshold that is a fixed bound (`min`, `max`). */
fun Threshold.limit(): Double = (bound as Bound.Fixed).limit

fun pack(
    id: String,
    vararg thresholds: Threshold,
    checks: List<String> = thresholds.map { it.measurement.check.value }.distinct(),
    appliesTo: Map<String, Set<Trait>> = emptyMap(),
) = Pack(PackId(id), "tests", PackStatus.AVAILABLE, checks.map(::CheckId), thresholds.toList(), appliesTo.mapKeys { CheckId(it.key) })
