package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.AttemptFacts
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunnerAttempts
import kotlinx.serialization.Serializable
import java.time.Instant

// The wire shapes of the runner's health (the spec's `RunnerHealth`, `RunnerKind`, `RunnerAttempt` and `RunnerReason`).

@Serializable
data class RunnerHealthDto(
    val status: String,
    val reasons: List<RunnerReasonDto>,
    val now: String,
    val due: RunnerKindDto,
    val sweep: RunnerKindDto,
    val sweepHours: Int?,
    val intervalSeconds: Int?,
)

@Serializable
data class RunnerKindDto(val newest: RunnerAttemptDto?, val consecutiveErrors: Int, val newestKept: RunnerAttemptDto?)

@Serializable
data class RunnerAttemptDto(
    val startedAt: String,
    val finishedAt: String,
    val exitCode: Int,
    val results: Int,
    val runId: String?,
    val note: String?,
    val trouble: Boolean,
    val sweepHours: Int?,
    val intervalSeconds: Int?,
)

/** Why the runner is not `OK`: a [code] about a [kind] of run, with the instant [at] it is old by or its errors' [count] and [note]. */
@Serializable
data class RunnerReasonDto(val code: String, val kind: String, val at: String?, val count: Int?, val note: String?)

internal fun RunAttempt.toDto(): RunnerAttemptDto =
    RunnerAttemptDto(startedAt.rfc3339(), finishedAt.rfc3339(), exitCode, results, runId, note, trouble, sweepHours, intervalSeconds)

internal fun AttemptFacts.toDto(): RunnerKindDto = RunnerKindDto(newest?.toDto(), consecutiveErrors, newestKept?.toDto())

internal fun RunnerAttempts.toDto(status: RunnerStatus, reasons: List<RunnerReason>, now: Instant): RunnerHealthDto =
    RunnerHealthDto(
        status = status.name,
        reasons = reasons.map { RunnerReasonDto(it.code.name, it.kind.name, it.at?.rfc3339(), it.count, it.note) },
        now = now.rfc3339(),
        due = due.toDto(),
        sweep = sweep.toDto(),
        sweepHours = sweepHours,
        intervalSeconds = intervalSeconds,
    )
