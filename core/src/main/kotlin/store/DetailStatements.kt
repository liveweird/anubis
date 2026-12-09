package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import java.time.Instant

// The read side's detail (`History`): what one result was made of, and the history of a repo and pack.

/** The result [id] with its thresholds, checks (with their findings) and measurements; `null` when there is no such result. */
internal suspend fun R2dbcTransaction.readDetail(id: Long): KeptDetail? {
    val row = ResultsTable.selectAll().where { ResultsTable.id eq id }.firstOrNull() ?: return null
    val thresholds = withAcceptances(
        ThresholdsTable.selectAll().where { ThresholdsTable.resultId eq id }.orderBy(ThresholdsTable.ordinal).map(::keptThreshold).toList(),
        row,
    )
    val measurements = keptMeasurements(listOf(id)).getOrDefault(id, emptyList())
    return KeptDetail(summaries(listOf(row)).single(), thresholds, keptChecks(id), measurements)
}

/**
 * [thresholds] of result [row], each ratchet with the acceptance that set the baseline it was judged against: the newest one made before
 * the result was kept, when its value is that baseline (a run that advanced the baseline since leaves nothing to point at).
 */
private suspend fun R2dbcTransaction.withAcceptances(thresholds: List<KeptThreshold>, row: ResultRow): List<KeptThreshold> {
    if (thresholds.none { it.kind == Bound.Kind.RATCHET && it.limit != null }) return thresholds
    val accepted = acceptancesBefore(row[ResultsTable.repo], row[ResultsTable.pack], row[ResultsTable.id].value)
    return thresholds.map { threshold ->
        val acceptance = accepted[threshold.check.value to threshold.measurement]
        if (threshold.kind == Bound.Kind.RATCHET && acceptance != null && acceptance.newValue == threshold.limit) {
            threshold.copy(acceptance = acceptance)
        } else {
            threshold
        }
    }
}

/**
 * Up to [limit] kept results of the repo and pack of result [id], the newest being [id] and the older ones those before it,
 * returned oldest first with their measurements; empty when there is no such result.
 */
internal suspend fun R2dbcTransaction.readTrend(id: Long, limit: Int): List<TrendPoint> {
    val anchor = ResultsTable.selectAll().where { ResultsTable.id eq id }.firstOrNull() ?: return emptyList()
    val rows = ResultsTable.selectAll()
        .where {
            (ResultsTable.repo eq anchor[ResultsTable.repo]) and (ResultsTable.pack eq anchor[ResultsTable.pack]) and
                (ResultsTable.id lessEq id)
        }
        .orderBy(ResultsTable.id, SortOrder.DESC)
        .limit(limit)
        .toList()
    val finished = finishTimes(rows.map { it[ResultsTable.runId] })
    val measurements = keptMeasurements(rows.map { it[ResultsTable.id].value })
    // A result whose run is gone was pruned between the two statements (each sees its own snapshot): it is left out, never a failure.
    return rows.asReversed().filter { it[ResultsTable.runId] in finished }.map { result ->
        val resultId = result[ResultsTable.id].value
        TrendPoint(
            resultId = resultId,
            runId = RunId(result[ResultsTable.runId]),
            at = finished.getValue(result[ResultsTable.runId]),
            verdict = Verdict.valueOf(result[ResultsTable.verdict]),
            score = result[ResultsTable.score],
            commit = result[ResultsTable.commitSha],
            measurements = measurements.getOrDefault(resultId, emptyList()),
        )
    }
}

/** When each of [runIds] finished, by run id (a run id with no run is absent). */
internal suspend fun R2dbcTransaction.finishTimes(runIds: List<String>): Map<String, Instant> =
    RunsTable.select(RunsTable.runId, RunsTable.finishedAt).where { RunsTable.runId inList runIds }
        .toList().associate { it[RunsTable.runId] to Instant.ofEpochMilli(it[RunsTable.finishedAt]) }

private fun keptThreshold(row: ResultRow) = KeptThreshold(
    ordinal = row[ThresholdsTable.ordinal],
    check = CheckId(row[ThresholdsTable.checkId]),
    measurement = row[ThresholdsTable.measurement],
    kind = Bound.Kind.valueOf(row[ThresholdsTable.boundKind]),
    limit = row[ThresholdsTable.boundLimit],
    value = row[ThresholdsTable.value],
    margin = row[ThresholdsTable.margin],
    outcome = ThresholdOutcome.valueOf(row[ThresholdsTable.outcome]),
    reason = row[ThresholdsTable.reason],
)

/** The checks of result [id] by check id, each with the findings kept for it in the order they were reported. */
private suspend fun R2dbcTransaction.keptChecks(id: Long): List<KeptCheck> {
    val findings = FindingsTable.selectAll().where { FindingsTable.resultId eq id }.orderBy(FindingsTable.ordinal).toList()
        .groupBy({ CheckId(it[FindingsTable.checkId]) }, ::keptFinding)
    return ChecksTable.selectAll().where { ChecksTable.resultId eq id }.orderBy(ChecksTable.checkId).map { row ->
        val check = CheckId(row[ChecksTable.checkId])
        KeptCheck(
            id = check,
            durationMs = row[ChecksTable.durationMs],
            error = row[ChecksTable.error],
            notApplicable = row[ChecksTable.notApplicable],
            provenance = provenance(row[ChecksTable.provenanceSource], row[ChecksTable.provenanceVersion]),
            findingCount = row[ChecksTable.findingCount],
            findings = findings.getOrDefault(check, emptyList()),
        )
    }.toList()
}

private fun keptFinding(row: ResultRow) = Finding(
    path = row[FindingsTable.path],
    line = row[FindingsTable.line],
    severity = Severity.valueOf(row[FindingsTable.severity]),
    message = row[FindingsTable.message],
)

/** The measurements of each of [resultIds], by result id, ordered by check and name. */
private suspend fun R2dbcTransaction.keptMeasurements(resultIds: List<Long>): Map<Long, List<KeptMeasurement>> =
    MeasurementsTable.selectAll().where { MeasurementsTable.resultId inList resultIds }
        .orderBy(MeasurementsTable.checkId to SortOrder.ASC, MeasurementsTable.name to SortOrder.ASC)
        .toList()
        .groupBy({ it[MeasurementsTable.resultId] }) { row ->
            KeptMeasurement(
                check = CheckId(row[MeasurementsTable.checkId]),
                name = row[MeasurementsTable.name],
                value = row[MeasurementsTable.value],
                unit = row[MeasurementsTable.unit],
                direction = Direction.valueOf(row[MeasurementsTable.direction]),
                baseline = row[MeasurementsTable.baseline],
                provenance = provenance(row[MeasurementsTable.provenanceSource], row[MeasurementsTable.provenanceVersion]),
            )
        }

/** The tool that measured, when both halves of its provenance were kept. */
private fun provenance(source: String?, version: String?) = if (source == null || version == null) null else Provenance(source, version)
