package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Threshold

/**
 * `buildtime.v0` (DESIGN.md M1-4): every repo declares its CI time budgets and stays within them. The bar is each repo's own
 * budget (the user's decision, a deliberate exception to D5), so the pack's thresholds are counts: a declared budget, and no
 * job whose recent median is over its alarm. A repo without `budgets.json` is a `FAIL` (Q12).
 */
object BuildTime {
    val PACK = Pack(
        id = PackId("buildtime.v0"),
        dimension = "build-times",
        status = PackStatus.AVAILABLE,
        checks = listOf(CiDurations.ID),
        thresholds = listOf(
            Threshold(MeasurementRef(CiDurations.ID, "budget_declared"), Bound.AtLeast(1.0)),
            Threshold(MeasurementRef(CiDurations.ID, "jobs_over_alarm"), Bound.AtMost(0.0)),
        ),
    )
}
