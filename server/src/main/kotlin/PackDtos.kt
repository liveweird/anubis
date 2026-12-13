package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.engine.PackCheckEntry
import ch.nokillswit.anubis.engine.PackEntry
import ch.nokillswit.anubis.engine.PackVersionRef
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Threshold
import kotlinx.serialization.Serializable

// The wire shapes of the catalogue pages (the spec's `PackList`, `PackSummary`, `PackDetail`, `PackCheck`, `PackThreshold`, `PackVersion`).
// `adoptedBy` is null when the store did not answer: "unknown", never "none".

@Serializable
data class PackListDto(val items: List<PackSummaryDto>)

@Serializable
data class PackSummaryDto(
    val id: String,
    val name: String,
    val version: String,
    val dimension: String,
    val status: String,
    val newest: Boolean,
    val adoptedBy: List<String>?,
)

@Serializable
data class PackDetailDto(
    val id: String,
    val name: String,
    val version: String,
    val dimension: String,
    val status: String,
    val newest: Boolean,
    val description: String,
    val checks: List<PackCheckDto>,
    val changelog: List<String>,
    val adoptedBy: List<String>?,
    val versions: List<PackVersionDto>,
)

@Serializable
data class PackCheckDto(
    val id: String,
    val measures: List<String>,
    val appliesTo: List<String>,
    val thresholds: List<PackThresholdDto>,
    val guidance: String?,
)

@Serializable
data class PackThresholdDto(val measurement: String, val kind: String, val limit: Double?)

@Serializable
data class PackVersionDto(val id: String, val version: String, val status: String)

internal fun PackEntry.toSummary(adoptedBy: List<String>?): PackSummaryDto = PackSummaryDto(
    id = id.value,
    name = name,
    version = version,
    dimension = dimension,
    status = status.name,
    newest = newest,
    adoptedBy = adoptedBy,
)

internal fun PackEntry.toDetail(adoptedBy: List<String>?): PackDetailDto = PackDetailDto(
    id = id.value,
    name = name,
    version = version,
    dimension = dimension,
    status = status.name,
    newest = newest,
    description = description,
    checks = checks.map { it.toDto() },
    changelog = changelog,
    adoptedBy = adoptedBy,
    versions = versions.map { it.toDto() },
)

private fun PackCheckEntry.toDto(): PackCheckDto = PackCheckDto(
    id = id.value,
    measures = measures,
    appliesTo = appliesTo.map { it.id },
    thresholds = thresholds.map { it.toDto() },
    guidance = guidance,
)

private fun Threshold.toDto(): PackThresholdDto = PackThresholdDto(
    measurement = measurement.name,
    kind = bound.kind.name,
    limit = (bound as? Bound.Fixed)?.limit,
)

private fun PackVersionRef.toDto(): PackVersionDto = PackVersionDto(id = id.value, version = version, status = status.name)
