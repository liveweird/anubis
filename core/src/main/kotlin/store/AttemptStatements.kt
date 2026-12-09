package ch.nokillswit.anubis.store

import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.insert
import org.jetbrains.exposed.v1.r2dbc.selectAll
import java.time.Instant

// The attempts of V5 and V6: the write side's insert with its retention, and the read side's view of each kind.

private const val ATTEMPTS_TABLE = "run_attempts"

/** The last column V6 added: a store that has it has the whole table. */
private const val V6_COLUMN = "interval_seconds"

/**
 * Inserts [attempt] and, in the same transaction, deletes the attempts of its kind that started more than [RunAttempt.RETENTION]
 * before it (the attempt's own start, not the clock: a replayed or backdated row prunes by its own time).
 */
internal suspend fun R2dbcTransaction.keepAttempt(attempt: RunAttempt) {
    RunAttemptsTable.insert {
        it[kind] = attempt.kind.name
        it[startedAt] = attempt.startedAt.toEpochMilli()
        it[finishedAt] = attempt.finishedAt.toEpochMilli()
        it[exitCode] = attempt.exitCode
        it[results] = attempt.results
        it[runId] = attempt.runId
        it[note] = attempt.note
        it[trouble] = attempt.trouble
        it[sweepHours] = attempt.sweepHours
        it[intervalSeconds] = attempt.intervalSeconds
    }
    val cutoff = attempt.startedAt.minus(RunAttempt.RETENTION).toEpochMilli()
    RunAttemptsTable.deleteWhere { (kind eq attempt.kind.name) and (startedAt less cutoff) }
}

/** The facts of both kinds; none at all when the store was never migrated to V6 (no `run_attempts` table or V6 columns: nothing yet). */
internal suspend fun R2dbcTransaction.readRunnerAttempts(): RunnerAttempts {
    val present = InformationSchemaColumns.selectAll()
        .where {
            (InformationSchemaColumns.schema eq SCHEMA) and (InformationSchemaColumns.table eq ATTEMPTS_TABLE) and
                (InformationSchemaColumns.name eq V6_COLUMN)
        }
        .toList()
        .isNotEmpty()
    if (!present) return RunnerAttempts.NONE
    // The loop's settings are the newest DUE attempt that KNOWS them: an older release's or a manual run's attempt, which says nothing,
    // never resets what the runner's own runs said.
    val due = RunAttemptsTable.kind eq RunKind.DUE.name
    val knowsSweep = RunAttemptsTable.selectAll().where { due and RunAttemptsTable.sweepHours.isNotNull() }
    val knowsInterval = RunAttemptsTable.selectAll().where { due and RunAttemptsTable.intervalSeconds.isNotNull() }
    val sweepHours = knowsSweep.newestFirst().limit(1).toList()
    val interval = knowsInterval.newestFirst().limit(1).toList()
    return RunnerAttempts(
        attemptFacts(RunKind.DUE),
        attemptFacts(RunKind.SWEEP),
        sweepHours.firstOrNull()?.get(RunAttemptsTable.sweepHours),
        interval.firstOrNull()?.get(RunAttemptsTable.intervalSeconds),
    )
}

/** The newest attempts of [kind] and the newest of them that kept a run (`run_attempts (kind, started_at DESC)` serves both). */
private suspend fun R2dbcTransaction.attemptFacts(kind: RunKind): AttemptFacts {
    val ofKind = RunAttemptsTable.kind eq kind.name
    val newest = RunAttemptsTable.selectAll().where { ofKind }.newestFirst().limit(AttemptFacts.ATTEMPTS_READ).toList().map(::attempt)
    val kept = RunAttemptsTable.selectAll().where { ofKind and RunAttemptsTable.runId.isNotNull() }.newestFirst().limit(1).toList()
    return AttemptFacts(newest.firstOrNull(), newest.takeWhile { it.isError }.size, kept.firstOrNull()?.let(::attempt))
}

private fun org.jetbrains.exposed.v1.r2dbc.Query.newestFirst() =
    orderBy(RunAttemptsTable.startedAt to SortOrder.DESC, RunAttemptsTable.id to SortOrder.DESC)

private fun attempt(row: ResultRow) = RunAttempt(
    kind = RunKind.valueOf(row[RunAttemptsTable.kind]),
    startedAt = Instant.ofEpochMilli(row[RunAttemptsTable.startedAt]),
    finishedAt = Instant.ofEpochMilli(row[RunAttemptsTable.finishedAt]),
    exitCode = row[RunAttemptsTable.exitCode],
    results = row[RunAttemptsTable.results],
    runId = row[RunAttemptsTable.runId],
    note = row[RunAttemptsTable.note],
    trouble = row[RunAttemptsTable.trouble],
    sweepHours = row[RunAttemptsTable.sweepHours],
    intervalSeconds = row[RunAttemptsTable.intervalSeconds],
)
