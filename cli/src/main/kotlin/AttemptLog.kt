package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import com.github.ajalt.clikt.core.CliktError
import java.time.Clock
import java.time.Instant

/**
 * What one run came to, for its exit code and its attempt: the [verdicts] its code is made of, how many [results] it produced, the run
 * it kept ([keptRunId], null when none), a [note] that says why there is little else to say ("nothing due", a skipped sweep) and the
 * first [checkError] of its results ("check error: pack/check: why"), which says why a run whose only trouble is a check is an `ERROR`.
 */
internal class Outcome(
    val verdicts: List<Verdict> = emptyList(),
    val results: Int = 0,
    val keptRunId: String? = null,
    val note: String? = null,
    val checkError: String? = null,
)

/** The first check of [run] that could not measure, in one short line, or null when every check measured. */
internal fun checkErrorOf(run: Run): String? = run.results.firstNotNullOfOrNull { result ->
    result.checks.firstOrNull { it.failed }?.let { "check error: ${result.pack.value}/${it.check.value}: ${it.outcome.error}" }
}

/**
 * One run's attempt (V5, V6): what [problem] and [remember] saw go wrong, and the one row the run leaves in the store when it ends,
 * [finish]ed with its [Outcome] and exit code, or by a crash ([crashed]). A `--due` run and a sweep (a [kind]) that uses the store
 * record; a local `--repo` run ([kind] null) and `--no-store` record nothing. The row goes through the SAME [session] the run used (the
 * environment's stacks), never a fresh default. [sweepHours] is the sweep setting the run ran under (0: off, null: not told) and
 * [intervalSeconds] the loop's interval between due runs (null: not told).
 */
internal class AttemptLog(
    private val kind: RunKind?,
    private val sweepHours: Int?,
    private val intervalSeconds: Int?,
    private val clock: Clock,
    private val session: () -> StoreSession,
    private val say: (String) -> Unit,
) {
    private val started: Instant = clock.instant()

    /** The first trouble of the run, in time: the words of the note it was said in. */
    private var firstTrouble: String? = null

    private var keptRunId: String? = null
    private var keptResults = 0

    /** A note that makes the run an `ERROR`: said as any, and remembered for the attempt. */
    fun problem(text: String) {
        say(text)
        remember(text)
    }

    /** Remembers [text] as a trouble that was said elsewhere (a store that failed, a report Toadie refused); only the first stays. */
    fun remember(text: String) {
        firstTrouble = firstTrouble ?: text
    }

    /** Remembers that the run kept [runId] with [results] results, so an attempt of a run that crashes afterwards says what it kept. */
    fun kept(runId: String, results: Int) {
        keptRunId = runId
        keptResults = results
    }

    /**
     * Records the run that ended with [code] after [outcome]: the note is the first trouble, else the outcome's, else a check error. A
     * check that could not measure is trouble too (an expired token must not hide behind another pair's FAIL).
     */
    fun finish(outcome: Outcome, code: Int) {
        val note = firstTrouble ?: outcome.note ?: outcome.checkError
        record(outcome, code, note, firstTrouble != null || outcome.checkError != null)
    }

    /**
     * Records a run [crash]ed before it could say anything (exit 3): a [CliktError] speaks for itself, anything else is only "internal
     * error: <kind>", never its message. A failure to record is added to the crash as suppressed: the ORIGINAL crash goes on.
     */
    fun crashed(crash: Throwable) {
        val note = when (crash) {
            is CliktError -> crash.message.orEmpty().removePrefix("anubis: ")
            else -> "internal error: ${crash.javaClass.simpleName}"
        }
        val outcome = Outcome(results = keptResults, keptRunId = keptRunId)
        runCatching { record(outcome, ExitCode.ERROR, note, trouble = true) }.onFailure { crash.addSuppressed(it) }
    }

    private fun record(outcome: Outcome, code: Int, note: String?, trouble: Boolean) {
        val attemptKind = kind ?: return
        session().recordAttempt(
            RunAttempt(
                attemptKind, started, clock.instant(), code, outcome.results, outcome.keptRunId, note?.let(RunAttempt::noteOf),
                trouble, sweepHours, intervalSeconds,
            ),
        )
    }
}
