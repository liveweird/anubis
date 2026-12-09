package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.store.KeptAcceptance
import ch.nokillswit.anubis.store.KeptCheck
import ch.nokillswit.anubis.store.KeptDetail
import ch.nokillswit.anubis.store.KeptMeasurement
import ch.nokillswit.anubis.store.KeptThreshold
import ch.nokillswit.anubis.store.TrendPoint
import kotlinx.serialization.Serializable

// The wire shapes of one result and its history (the spec's schemas), mapped from :core's History types; see RunDtos.kt.

@Serializable
data class ResultDetailDto(
    val result: ResultSummaryDto,
    val thresholds: List<ThresholdDto>,
    val checks: List<CheckDto>,
    val measurements: List<MeasurementDto>,
)

@Serializable
data class ThresholdDto(
    val ordinal: Int,
    val check: String,
    val measurement: String,
    val kind: String,
    val limit: Double?,
    val value: Double?,
    val margin: Double?,
    val outcome: String,
    val reason: String?,
    val acceptance: AcceptanceDto?,
)

/**
 * A re-acceptance of a ratchet's baseline (`anubis baseline accept`): what moved ([check], [measurement], [oldValue] to [newValue]),
 * why ([reason], the user's own text) and when. The store keeps no who.
 */
@Serializable
data class AcceptanceDto(
    val id: Long,
    val check: String,
    val measurement: String,
    val oldValue: Double?,
    val newValue: Double,
    val reason: String,
    val acceptedAt: String,
)

@Serializable
data class CheckDto(
    val id: String,
    val durationMs: Long?,
    val error: String?,
    val notApplicable: String?,
    val provenance: ProvenanceDto?,
    val findingCount: Int,
    val findings: List<FindingDto>,
)

@Serializable
data class ProvenanceDto(val source: String, val version: String)

@Serializable
data class FindingDto(val path: String, val line: Int?, val severity: String, val message: String)

@Serializable
data class MeasurementDto(
    val check: String,
    val name: String,
    val value: Double,
    val unit: String,
    val direction: String,
    val baseline: Double?,
    val provenance: ProvenanceDto?,
)

@Serializable
data class HistoryDto(val items: List<TrendPointDto>)

@Serializable
data class TrendPointDto(
    val resultId: Long,
    val runId: String,
    val at: String,
    val verdict: String,
    val score: Int?,
    val commit: String?,
    val measurements: List<MeasurementDto>,
)

internal fun KeptDetail.toDto(): ResultDetailDto = ResultDetailDto(
    result = result.toDto(),
    thresholds = thresholds.map { it.toDto() },
    checks = checks.map { it.toDto() },
    measurements = measurements.map { it.toDto() },
)

private fun KeptThreshold.toDto(): ThresholdDto = ThresholdDto(
    ordinal = ordinal,
    check = check.value,
    measurement = measurement,
    kind = kind.name,
    limit = limit,
    value = value,
    margin = margin,
    outcome = outcome.name,
    reason = reason,
    acceptance = acceptance?.toDto(),
)

internal fun KeptAcceptance.toDto(): AcceptanceDto = AcceptanceDto(
    id = id,
    check = check.value,
    measurement = measurement,
    oldValue = oldValue,
    newValue = newValue,
    reason = reason,
    acceptedAt = acceptedAt.rfc3339(),
)

private fun KeptCheck.toDto(): CheckDto = CheckDto(
    id = id.value,
    durationMs = durationMs,
    error = error,
    notApplicable = notApplicable,
    provenance = provenance?.toDto(),
    findingCount = findingCount,
    findings = findings.map { it.toDto() },
)

private fun Provenance.toDto(): ProvenanceDto = ProvenanceDto(source, version)

private fun Finding.toDto(): FindingDto = FindingDto(path, line, severity.name, message)

private fun KeptMeasurement.toDto(): MeasurementDto = MeasurementDto(
    check = check.value,
    name = name,
    value = value,
    unit = unit,
    direction = direction.name,
    baseline = baseline,
    provenance = provenance?.toDto(),
)

internal fun TrendPoint.toDto(): TrendPointDto = TrendPointDto(
    resultId = resultId,
    runId = runId.value,
    at = at.rfc3339(),
    verdict = verdict.name,
    score = score,
    commit = commit,
    measurements = measurements.map { it.toDto() },
)
