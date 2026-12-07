package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.ThresholdResult
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.DoubleColumnType
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll

/** How many findings of one check a result keeps; the check's `finding_count` says how many it reported. */
internal const val MAX_FINDINGS_KEPT = 200

/**
 * The baseline upsert: the database enforces "only better". A first value inserts; a later one replaces the stored value only when
 * it is strictly better the way the measurement's direction NOW says (the evaluator judges by the same direction), and a stored
 * baseline whose direction differs is reset to the new value, never moved by the old direction. `RETURNING 1` makes a replaced or
 * inserted row an answer row, so the rows that come back are the baselines set or advanced. Every `?` is cast because the R2DBC
 * driver sends them untyped.
 */
private const val ADVANCE_BASELINE = """
INSERT INTO baselines (repo, pack, check_id, measurement, value, direction, run_id, set_at)
VALUES (CAST(? AS text), CAST(? AS text), CAST(? AS text), CAST(? AS text),
        CAST(? AS float8), CAST(? AS text), CAST(? AS text), CAST(? AS int8))
ON CONFLICT (repo, pack, check_id, measurement) DO UPDATE
SET value = EXCLUDED.value, direction = EXCLUDED.direction, run_id = EXCLUDED.run_id, set_at = EXCLUDED.set_at
WHERE baselines.direction <> EXCLUDED.direction
   OR (EXCLUDED.direction = 'LOWER_IS_BETTER' AND EXCLUDED.value < baselines.value)
   OR (EXCLUDED.direction = 'HIGHER_IS_BETTER' AND EXCLUDED.value > baselines.value)
RETURNING 1"""

/** The accepted values stored for [keys]: the rows of their repos and packs, narrowed to exactly the keys asked. */
internal suspend fun R2dbcTransaction.readBaselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> {
    val repos = keys.mapTo(mutableSetOf()) { it.repo }
    val packs = keys.mapTo(mutableSetOf()) { it.pack.value }
    val rows = BaselinesTable.selectAll().where { (BaselinesTable.repo inList repos) and (BaselinesTable.pack inList packs) }.toList()
    return rows.associate { baselineKey(it) to it[BaselinesTable.value] }.filterKeys { it in keys }
}

private fun baselineKey(row: ResultRow) = BaselineKey(
    repo = row[BaselinesTable.repo],
    pack = PackId(row[BaselinesTable.pack]),
    measurement = MeasurementRef(CheckId(row[BaselinesTable.checkId]), row[BaselinesTable.measurement]),
)

/**
 * The key of the transaction-scoped advisory lock every [keepRun] takes first: "anubis" in ASCII (0x616E75626973). Keeps are
 * serialised on it, so a keep reads its previous scores only after every earlier keep has committed, and the result ids, which a
 * sequence hands out at insert, are in the order the keeps' previous scores were read: what the read side derives for a result
 * (`lastScore` over the ids below it) equals the 6.9 delta. The lock is released at commit or rollback; a keep that waits on one
 * held for too long is bounded by the statement and call time-outs like any statement. No other code takes this key.
 */
internal const val KEEP_LOCK_KEY = 0x616E75626973L

/**
 * Keeps [run] row for row: the run, each result with its detail and measurements, and the baselines the ratchets advance. The
 * keeps are serialised first ([KEEP_LOCK_KEY]); the previous scores are read next, in the same transaction, so every row found is
 * an earlier result and no overlapping keep can slip one in between.
 */
internal suspend fun R2dbcTransaction.keepRun(run: Run, kind: RunKind): Recorded {
    // `exec` answers a nullable flow of the returned rows; listOfNotNull counts them (collecting the flow runs the statement).
    listOfNotNull(exec("SELECT pg_advisory_xact_lock($KEEP_LOCK_KEY)", explicitStatementType = StatementType.SELECT) { 1 })
        .forEach { it.count() }
    val previous = readPreviousScores(run.results)
    RunsTable.insert {
        it[runId] = run.id.value
        it[RunsTable.kind] = kind.name
        it[anubisVersion] = run.anubisVersion
        it[startedAt] = run.startedAt.toEpochMilli()
        it[finishedAt] = run.finishedAt.toEpochMilli()
    }
    return Recorded(run.results.size, run.results.sumOf { keepResult(run, it) }, previous)
}

/**
 * The score of the newest kept result with one, for each (repo address, pack id) of [results] that has any ([lastScore]). A result
 * without a score (`NOT_APPLICABLE`) is skipped, not a gap.
 */
private suspend fun R2dbcTransaction.readPreviousScores(results: List<PackResult>): Map<Pair<String, PackId>, Int> =
    results.mapTo(mutableSetOf()) { it.repo.address to it.pack }.mapNotNull { (repo, pack) ->
        lastScore(repo, pack.value)?.let { (repo to pack) to it }
    }.toMap()

/**
 * The score of the newest kept result with one of ([repo] address, [pack] id) whose id is below [before] (the index `results (repo,
 * pack, id DESC)` serves the read), or `null` when there is none. THE rule of "the last time": the 6.9 message's delta reads it
 * before a run is inserted (nothing is above it), and the report app reads it for each kept result (`before` = that result's id).
 */
internal suspend fun R2dbcTransaction.lastScore(repo: String, pack: String, before: Long = Long.MAX_VALUE): Int? =
    ResultsTable.select(ResultsTable.score)
        .where {
            (ResultsTable.repo eq repo) and (ResultsTable.pack eq pack) and ResultsTable.score.isNotNull() and (ResultsTable.id less before)
        }
        .orderBy(ResultsTable.id, SortOrder.DESC)
        .limit(1)
        .mapNotNull { it[ResultsTable.score] }
        .firstOrNull()

/**
 * Keeps one result with what it was made of: its thresholds, its checks (those that ran and those that do not apply) with their
 * first findings, and the measurements; the number of baselines it set or advanced.
 */
private suspend fun R2dbcTransaction.keepResult(run: Run, result: PackResult): Int {
    val resultId = ResultsTable.insert {
        it[runId] = run.id.value
        it[repo] = result.repo.address
        it[pack] = result.pack.value
        it[verdict] = result.verdict.name
        it[score] = result.score
        it[commitSha] = result.commit
    }[ResultsTable.id].value
    result.thresholds.forEachIndexed { ordinal, threshold -> keepThreshold(resultId, ordinal, threshold) }
    result.checks.forEach { keepCheck(resultId, it) }
    result.notApplicable.forEach { (check, why) -> keepNotApplicable(resultId, check, why) }
    val ratchets = result.thresholds.filter { it.threshold.bound is Bound.Ratchet }.associateBy { it.threshold.measurement }
    val kept = KeptResult(run, result, resultId)
    return result.checks.filterNot { it.failed }.sumOf { check ->
        check.outcome.measurements.sumOf { keepMeasurement(kept, check, it, ratchets[MeasurementRef(check.check, it.name)]) }
    }
}

/** The result a measurement is kept under: its run, the result itself and the id the database gave its row. */
private class KeptResult(val run: Run, val result: PackResult, val id: Long)

/**
 * One threshold as the JSON report maps it, the measurement by its name (its check has a column). The reason is why it does not
 * apply, or why the baselines could not be read.
 */
private suspend fun R2dbcTransaction.keepThreshold(resultId: Long, position: Int, result: ThresholdResult) {
    ThresholdsTable.insert {
        it[ThresholdsTable.resultId] = resultId
        it[ordinal] = position
        it[checkId] = result.threshold.measurement.check.value
        it[measurement] = result.threshold.measurement.name
        it[boundKind] = result.threshold.bound.kind.name
        it[boundLimit] = result.limit?.limit
        it[value] = result.value
        it[margin] = result.margin
        it[outcome] = result.outcome.name
        it[reason] = result.notApplicable ?: result.unreadable
    }
}

/** One check that ran, with its error and provenance, and the first [MAX_FINDINGS_KEPT] of its findings (the count is all of them). */
private suspend fun R2dbcTransaction.keepCheck(resultId: Long, check: CheckResult) {
    ChecksTable.insert {
        it[ChecksTable.resultId] = resultId
        it[checkId] = check.check.value
        it[durationMs] = check.durationMs
        it[error] = check.outcome.error
        it[provenanceSource] = check.outcome.provenance?.source
        it[provenanceVersion] = check.outcome.provenance?.version
        it[findingCount] = check.outcome.findings.size
    }
    check.outcome.findings.take(MAX_FINDINGS_KEPT).forEachIndexed { position, finding ->
        FindingsTable.insert {
            it[FindingsTable.resultId] = resultId
            it[checkId] = check.check.value
            it[ordinal] = position
            it[path] = finding.path
            it[line] = finding.line
            it[severity] = finding.severity.name
            it[message] = finding.message
        }
    }
}

/** One check that does not apply to the repo: it never ran, so it has no duration, and says why. */
private suspend fun R2dbcTransaction.keepNotApplicable(resultId: Long, check: CheckId, why: String) {
    ChecksTable.insert {
        it[ChecksTable.resultId] = resultId
        it[checkId] = check.value
        it[notApplicable] = why
        it[findingCount] = 0
    }
}

/**
 * Keeps one measurement, with the baseline a ratchet judged it against; 1 when the ratchet then set or advanced its baseline.
 * A ratchet that could not read its baselines moves nothing.
 */
private suspend fun R2dbcTransaction.keepMeasurement(
    kept: KeptResult,
    check: CheckResult,
    measurement: Measurement,
    ratchet: ThresholdResult?,
): Int {
    MeasurementsTable.insert {
        it[MeasurementsTable.resultId] = kept.id
        it[checkId] = check.check.value
        it[name] = measurement.name
        it[value] = measurement.value
        it[unit] = measurement.unit
        it[direction] = measurement.direction.name
        it[baseline] = ratchet?.baseline
        it[provenanceSource] = check.outcome.provenance?.source
        it[provenanceVersion] = check.outcome.provenance?.version
    }
    if (ratchet == null || ratchet.unreadable != null) return 0
    val args = listOf(
        TextColumnType() to kept.result.repo.address,
        TextColumnType() to kept.result.pack.value,
        TextColumnType() to check.check.value,
        TextColumnType() to measurement.name,
        DoubleColumnType() to measurement.value,
        TextColumnType() to measurement.direction.name,
        TextColumnType() to kept.run.id.value,
        LongColumnType() to kept.run.finishedAt.toEpochMilli(),
    )
    // `exec` answers a nullable flow of the returned rows; listOfNotNull counts them without a branch of its own.
    return listOfNotNull(exec(ADVANCE_BASELINE, args, StatementType.SELECT) { 1 }).sumOf { it.count() }
}
