package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.plain
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update
import java.time.Instant

private fun allOf(conditions: List<Op<Boolean>>): Op<Boolean> =
    conditions.fold<Op<Boolean>, Op<Boolean>>(Op.TRUE) { all, next -> all and next }

/**
 * The baselines of [repo] and [pack] (`null`: any), in key order, each with the reason of the acceptance that set it when one did.
 * A baseline is an acceptance's when an acceptance wrote exactly this value at exactly this time (it sets `set_at` to its own time): a
 * kept run that advanced it afterwards wrote another value and, as its `set_at`, the time it finished.
 */
internal suspend fun R2dbcTransaction.listBaselines(repo: String?, pack: String?): List<StoredBaseline> {
    val rows = BaselinesTable.selectAll()
        .where { allOf(listOfNotNull(repo?.let { BaselinesTable.repo eq it }, pack?.let { BaselinesTable.pack eq it })) }
        .orderBy(
            BaselinesTable.repo to SortOrder.ASC,
            BaselinesTable.pack to SortOrder.ASC,
            BaselinesTable.checkId to SortOrder.ASC,
            BaselinesTable.measurement to SortOrder.ASC,
        )
        .toList()
    val acceptances = BaselineAcceptancesTable.selectAll()
        .where {
            allOf(listOfNotNull(repo?.let { BaselineAcceptancesTable.repo eq it }, pack?.let { BaselineAcceptancesTable.pack eq it }))
        }
        .orderBy(BaselineAcceptancesTable.id to SortOrder.ASC)
        .toList()
    // The newest acceptance of each key: the list is oldest first, so the last of a key wins.
    val latest = acceptances.associateBy(::acceptanceKey)
    return rows.map { row ->
        val key = heldKey(row)
        val accepted = latest[key]?.takeIf {
            (it[BaselineAcceptancesTable.acceptedAt] to it[BaselineAcceptancesTable.newValue]) ==
                (row[BaselinesTable.setAt] to row[BaselinesTable.value])
        }
        StoredBaseline(
            repo = row[BaselinesTable.repo],
            pack = PackId(row[BaselinesTable.pack]),
            measurement = MeasurementRef(CheckId(row[BaselinesTable.checkId]), row[BaselinesTable.measurement]),
            value = row[BaselinesTable.value],
            setAt = Instant.ofEpochMilli(row[BaselinesTable.setAt]),
            runId = row[BaselinesTable.runId],
            acceptedBecause = accepted?.get(BaselineAcceptancesTable.reason),
        )
    }
}

private fun acceptanceKey(row: ResultRow) = listOf(
    row[BaselineAcceptancesTable.repo], row[BaselineAcceptancesTable.pack],
    row[BaselineAcceptancesTable.checkId], row[BaselineAcceptancesTable.measurement],
)

private fun heldKey(row: ResultRow) = listOf(
    row[BaselinesTable.repo], row[BaselinesTable.pack], row[BaselinesTable.checkId], row[BaselinesTable.measurement],
)

/** What an acceptance looks for: [value] (better the way [direction] says) of result [resultId] of run [runId], or why there is none. */
private sealed interface Newest {
    data class Measured(val resultId: Long, val runId: String, val value: Double, val direction: Direction) : Newest

    data class Missing(val why: String) : Newest
}

/**
 * Re-accepts [acceptance]'s baseline at [at] (epoch ms): the keep lock first (so no run moves the baseline between the read and
 * the write), then the newest kept result of the repo and pack (whatever its verdict: the value now is the value now), the
 * measurement in it and the baseline there is. Only the value [BaselineAcceptance.value] the user reviewed is accepted: a newer kept
 * value is refused. The baseline is written and the acceptance recorded in this one transaction. A refusal names what was looked for
 * and changes nothing.
 */
internal suspend fun R2dbcTransaction.acceptBaseline(acceptance: BaselineAcceptance, at: Long): AcceptanceOutcome {
    takeKeepLock()
    return when (val newest = newestMeasured(acceptance)) {
        is Newest.Missing -> AcceptanceOutcome.Refused(newest.why)
        is Newest.Measured -> notReviewed(acceptance, newest) ?: settle(acceptance, newest, at)
    }
}

private suspend fun R2dbcTransaction.newestMeasured(acceptance: BaselineAcceptance): Newest {
    val repo = acceptance.repo
    val pack = acceptance.pack.value
    val check = acceptance.measurement.check.value
    val name = acceptance.measurement.name
    val result = ResultsTable.selectAll()
        .where { (ResultsTable.repo eq repo) and (ResultsTable.pack eq pack) }
        .orderBy(ResultsTable.id to SortOrder.DESC)
        .limit(1)
        .firstOrNull()
        ?: return Newest.Missing("no result of $pack for $repo has been kept")
    val resultId = result[ResultsTable.id].value
    val runId = result[ResultsTable.runId]
    return measurementOf(resultId, check, name)?.let {
        Newest.Measured(resultId, runId, it[MeasurementsTable.value], Direction.valueOf(it[MeasurementsTable.direction]))
    } ?: Newest.Missing("the newest kept result of $pack for $repo (result $resultId, run $runId) has no measurement $check.$name")
}

private suspend fun R2dbcTransaction.measurementOf(resultId: Long, check: String, name: String): ResultRow? =
    MeasurementsTable.selectAll()
        .where { (MeasurementsTable.resultId eq resultId) and (MeasurementsTable.checkId eq check) and (MeasurementsTable.name eq name) }
        .firstOrNull()

/** Why [newest] is not the value the user reviewed, or null when it is: a run kept another since, and nothing may be accepted blind. */
private fun notReviewed(acceptance: BaselineAcceptance, newest: Newest.Measured): AcceptanceOutcome.Refused? =
    if (newest.value == acceptance.value) {
        null
    } else {
        AcceptanceOutcome.Refused(
            "the newest kept value of ${acceptance.measurement} is ${newest.value.plain()} " +
                "(result ${newest.resultId}, run ${newest.runId}), not ${acceptance.value.plain()}: review it and accept that value",
        )
    }

/** Writes the baseline and the acceptance, unless the baseline there is is not worse than [newest]'s value: then nothing changes. */
private suspend fun R2dbcTransaction.settle(acceptance: BaselineAcceptance, newest: Newest.Measured, at: Long): AcceptanceOutcome {
    val repo = acceptance.repo
    val pack = acceptance.pack.value
    val check = acceptance.measurement.check.value
    val name = acceptance.measurement.name
    val held = {
        (BaselinesTable.repo eq repo) and (BaselinesTable.pack eq pack) and
            (BaselinesTable.checkId eq check) and (BaselinesTable.measurement eq name)
    }
    val oldValue = BaselinesTable.selectAll().where { held() }.firstOrNull()?.get(BaselinesTable.value)
    if (oldValue != null && !worse(newest.value, oldValue, newest.direction)) {
        val newestValue = newest.value.plain()
        return AcceptanceOutcome.Refused(
            if (newest.value == oldValue) {
                "nothing to accept: the baseline already holds the newest value $newestValue"
            } else {
                "nothing to accept: the newest value $newestValue is not worse than the baseline ${oldValue.plain()}"
            },
        )
    }
    // The baseline first, the acceptance second: both or neither (the transaction), and a row Postgres refuses undoes the baseline.
    if (oldValue == null) {
        BaselinesTable.insert {
            it[BaselinesTable.repo] = repo
            it[BaselinesTable.pack] = pack
            it[checkId] = check
            it[measurement] = name
            it[value] = newest.value
            it[direction] = newest.direction.name
            it[runId] = newest.runId
            it[setAt] = at
        }
    } else {
        BaselinesTable.update({ held() }) {
            it[value] = newest.value
            it[direction] = newest.direction.name
            it[runId] = newest.runId
            it[setAt] = at
        }
    }
    BaselineAcceptancesTable.insert {
        it[BaselineAcceptancesTable.repo] = repo
        it[BaselineAcceptancesTable.pack] = pack
        it[checkId] = check
        it[measurement] = name
        it[BaselineAcceptancesTable.oldValue] = oldValue
        it[newValue] = newest.value
        it[reason] = acceptance.reason
        it[acceptedAt] = at
        it[resultId] = newest.resultId
    }
    return AcceptanceOutcome.Accepted(oldValue, newest.value, newest.resultId, newest.runId)
}

/** Whether [value] is strictly worse than [baseline] the way [direction] says: the ratchet's own reading, which a regression is. */
private fun worse(value: Double, baseline: Double, direction: Direction): Boolean =
    if (direction == Direction.LOWER_IS_BETTER) value > baseline else value < baseline
