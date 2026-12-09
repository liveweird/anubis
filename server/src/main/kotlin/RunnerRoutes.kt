package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.RunnerAttempts
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** What the runner's attempts add up to: `UNKNOWN` when none is recorded (or the store predates them), else the worst of the reasons. */
enum class RunnerStatus { OK, STALE, FAILING, UNKNOWN }

/** What a [RunnerReason] says: a kind of run with no recent attempt, no recent kept sweep, or a row of errors. */
enum class ReasonCode { NO_RECENT_ATTEMPT, NO_RECENT_KEPT_SWEEP, CONSECUTIVE_ERRORS }

/** One reason the runner is not `OK`: [at] is the instant it is old by (the stale ones), [count] and [note] the errors in a row. */
class RunnerReason(val code: ReasonCode, val kind: RunKind, val at: Instant? = null, val count: Int? = null, val note: String? = null)

/**
 * How long a kind of run may go without ANY attempt before the runner is `STALE`, at the loop's default interval (3600 s,
 * `ops/schedule/anubis-due`): twice the interval, so one missed tick is not an alarm and two are. It is twice the interval the runner
 * recorded (`intervalSeconds`, [attemptLimit]) and never less than this, so a runner set to every three hours is late after six. An
 * attempt's age is counted from the later of its start and its finish (a sweep that has run for 50 minutes is not late for it: its row
 * is written when it ends).
 */
val ATTEMPT_STALE_AFTER: Duration = Duration.ofHours(2)

/** The sweep setting the loop runs under when an attempt does not say (`ANUBIS_SWEEP_HOURS`'s default). */
const val DEFAULT_SWEEP_HOURS = 24L

/** How many errors in a row make the runner `FAILING`: one is a bad hour, two a coincidence, three a pattern. */
const val FAILING_AFTER_ERRORS = 3

/**
 * The runner's health: what its recorded attempts (V5, V6) say, judged against [Clock]. A store that cannot answer is a `503`; one that
 * has no attempts (new, or older than V6, which lacks the columns) answers `UNKNOWN`, not an error.
 */
fun Route.runnerRoutes(reads: HistoryReads, clock: Clock) {
    get("/api/v1/runner") {
        val attempts = reads.read { runnerAttempts() }
        val now = clock.instant()
        val reasons = judge(attempts, now)
        call.respond(attempts.toDto(statusOf(attempts, reasons), reasons, now))
    }
}

/** The status the [reasons] give [attempts]: a row of errors is `FAILING`, anything else wrong `STALE`, no attempt at all `UNKNOWN`. */
internal fun statusOf(attempts: RunnerAttempts, reasons: List<RunnerReason>): RunnerStatus = when {
    attempts.due.newest == null && attempts.sweep.newest == null -> RunnerStatus.UNKNOWN
    reasons.any { it.code == ReasonCode.CONSECUTIVE_ERRORS } -> RunnerStatus.FAILING
    reasons.isNotEmpty() -> RunnerStatus.STALE
    else -> RunnerStatus.OK
}

/**
 * Everything wrong with [attempts] at [now], a kind of run at a time (due first): no attempt for [attemptLimit], no kept sweep for its
 * setting's hours plus that limit, and [FAILING_AFTER_ERRORS] errors in a row. The settings are the newest DUE attempts' that recorded
 * them (the read side finds them): the sweep setting `sweepHours`, switched off (0) and the sweep is not judged at all; N hours and a kept
 * sweep is late after N hours plus the limit; not known (an older row), 24, so 26 at the default interval; and the loop's
 * `intervalSeconds` (not known: the default, so a 2 hour limit). A kind with no attempt at all is judged by nothing: only a kind that was
 * seen can go quiet, and a sweep with attempts but none that kept a run is not judged by its kept age (the attempts that skip say the
 * last kept one was recent).
 */
internal fun judge(attempts: RunnerAttempts, now: Instant): List<RunnerReason> {
    val sweepOn = attempts.sweepHours != RunAttempt.SWEEP_OFF
    val limit = attemptLimit(attempts.intervalSeconds)
    val keptLimit = Duration.ofHours(attempts.sweepHours?.takeIf { it > 0 }?.toLong() ?: DEFAULT_SWEEP_HOURS).plus(limit)
    val kinds = listOfNotNull(RunKind.DUE to attempts.due, (RunKind.SWEEP to attempts.sweep).takeIf { sweepOn })
    val quiet = kinds.mapNotNull { (kind, facts) ->
        facts.newest?.takeIf { older(it, now, limit) }
            ?.let { RunnerReason(ReasonCode.NO_RECENT_ATTEMPT, kind, at = it.lastSeen()) }
    }
    val unkept = attempts.sweep.newestKept?.takeIf { sweepOn && older(it, now, keptLimit) }
        ?.let { RunnerReason(ReasonCode.NO_RECENT_KEPT_SWEEP, RunKind.SWEEP, at = it.lastSeen()) }
    val failing = kinds.mapNotNull { (kind, facts) ->
        facts.takeIf { it.consecutiveErrors >= FAILING_AFTER_ERRORS }
            ?.let { RunnerReason(ReasonCode.CONSECUTIVE_ERRORS, kind, count = it.consecutiveErrors, note = it.newest?.note) }
    }
    return quiet + listOfNotNull(unkept) + failing
}

/** Twice the loop's [intervalSeconds] and at least [ATTEMPT_STALE_AFTER]; the latter when the interval is not known. */
internal fun attemptLimit(intervalSeconds: Int?): Duration =
    maxOf(ATTEMPT_STALE_AFTER, Duration.ofSeconds(2L * (intervalSeconds ?: 0)))

/** When the attempt was last heard of: the later of its start and its finish. */
private fun RunAttempt.lastSeen(): Instant = maxOf(startedAt, finishedAt)

private fun older(attempt: RunAttempt, now: Instant, limit: Duration): Boolean = Duration.between(attempt.lastSeen(), now) > limit
