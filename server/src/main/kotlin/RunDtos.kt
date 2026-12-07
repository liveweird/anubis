package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.KeptResultSummary
import ch.nokillswit.anubis.store.KeptRun
import ch.nokillswit.anubis.store.KeptRunItem
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.format.DateTimeFormatter

// The wire shapes of the read API (the spec's schemas, `openapi/documentation.yaml`), mapped from :core's History types. Enums go
// out as their names, instants as RFC 3339 in UTC, and a value that may be missing is an explicit null (the spec's `nullable`).

/** An instant as RFC 3339 in UTC (`2026-12-07T10:00:00Z`, with fractional seconds only when there are any). */
internal fun Instant.rfc3339(): String = DateTimeFormatter.ISO_INSTANT.format(this)

@Serializable
data class ReadyResponse(val status: String, val schemaVersion: Int)

@Serializable
data class RunSummaryDto(
    val id: String,
    val kind: String,
    val anubisVersion: String,
    val startedAt: String,
    val finishedAt: String,
    val results: Int,
    val verdicts: Map<String, Int>,
)

@Serializable
data class RunDto(
    val id: String,
    val kind: String,
    val anubisVersion: String,
    val startedAt: String,
    val finishedAt: String,
    val results: List<ResultSummaryDto>,
)

@Serializable
data class ResultSummaryDto(
    val id: Long,
    val repo: String,
    val name: String,
    val pack: String,
    val verdict: String,
    val score: Int?,
    val previousScore: Int?,
    val commit: String?,
    val detailed: Boolean,
    val thresholds: Int,
    val breaking: Int,
)

internal fun KeptRunItem.toDto(): RunSummaryDto = RunSummaryDto(
    id = header.id.value,
    kind = header.kind.name,
    anubisVersion = header.anubisVersion,
    startedAt = header.startedAt.rfc3339(),
    finishedAt = header.finishedAt.rfc3339(),
    results = results,
    verdicts = verdicts.entries.sortedBy { it.key.ordinal }.associate { it.key.name to it.value },
)

internal fun KeptRun.toDto(): RunDto = RunDto(
    id = header.id.value,
    kind = header.kind.name,
    anubisVersion = header.anubisVersion,
    startedAt = header.startedAt.rfc3339(),
    finishedAt = header.finishedAt.rfc3339(),
    results = results.map { it.toDto() },
)

internal fun KeptResultSummary.toDto(): ResultSummaryDto = ResultSummaryDto(
    id = id,
    repo = repo,
    name = name,
    pack = pack.value,
    verdict = verdict.name,
    score = score,
    previousScore = previousScore,
    commit = commit,
    detailed = detailed,
    thresholds = thresholds,
    breaking = breaking,
)
