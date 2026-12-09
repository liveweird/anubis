package ch.nokillswit.anubis.store

import java.time.Duration
import java.time.Instant

/**
 * One attempt of `anubis run --due` or `anubis run --all` as the history store records it (V5, 0.26.0, `.claude/docs/persistence.md`
 * "Every attempt of the runner"): [exitCode] is what the command returned, [results] how many results the run produced (kept or not),
 * [runId] the run it kept (null when it kept none: nothing due, a skipped sweep, a store that failed) and [note] one short line, or null.
 * [trouble] (V6) says the run had trouble whatever its exit code was (a FAIL result hides a failed Toadie report in exit 1), and
 * [sweepHours] (V6) the sweep setting it ran under: [RunAttempt.SWEEP_OFF] when switched off, the hours between sweeps, null when not
 * known, and [intervalSeconds] (V6) the loop's interval between due runs (null when not known). A due run with nothing due keeps no run,
 * and a run that fails before it keeps leaves nothing else behind, so the attempts are what tells "the runner is up" from "the runner
 * is gone".
 */
data class RunAttempt(
    val kind: RunKind,
    val startedAt: Instant,
    val finishedAt: Instant,
    val exitCode: Int,
    val results: Int,
    val runId: String?,
    val note: String?,
    val trouble: Boolean = false,
    val sweepHours: Int? = null,
    val intervalSeconds: Int? = null,
) {
    init {
        require(note == null || note.length <= MAX_NOTE_LENGTH) { "an attempt's note is at most $MAX_NOTE_LENGTH characters" }
    }

    /** Whether this attempt was an `ERROR`: any exit but 0 (pass) and 1 (a normal `FAIL` verdict), or a run that had [trouble]. */
    val isError: Boolean get() = (exitCode != EXIT_PASS && exitCode != EXIT_FAIL) || trouble

    companion object {
        /** The [sweepHours] of a sweep that is switched off. */
        const val SWEEP_OFF = 0

        /** The longest note an attempt keeps. */
        const val MAX_NOTE_LENGTH = 200

        /** How long an attempt is kept: each insert deletes the rows of its own kind older than this, in its own transaction. */
        val RETENTION: Duration = Duration.ofDays(90)

        private const val EXIT_PASS = 0
        private const val EXIT_FAIL = 1
        private const val ELLIPSIS = "…"
        private val WHITESPACE = Regex("\\s+")

        /** [line] cut to leave room for the ellipsis, never between the two halves of a surrogate pair. */
        private fun cut(line: String): String {
            val end = MAX_NOTE_LENGTH - ELLIPSIS.length
            return line.take(if (line[end - 1].isHighSurrogate()) end - 1 else end)
        }

        /** [text] as a note: one line, trimmed, and cut to [MAX_NOTE_LENGTH] characters with an ellipsis; null for a blank one. */
        fun noteOf(text: String): String? {
            val line = text.replace(WHITESPACE, " ").trim()
            return when {
                line.isEmpty() -> null
                line.length <= MAX_NOTE_LENGTH -> line
                else -> cut(line) + ELLIPSIS
            }
        }
    }
}

/**
 * What the attempts of one kind say: the [newest] attempt, how many of the newest ones in a row ended in an `ERROR`
 * ([consecutiveErrors], read from at most [ATTEMPTS_READ] of them), and the [newestKept] one that kept a run. All empty (null, 0, null)
 * when there is none.
 */
data class AttemptFacts(val newest: RunAttempt?, val consecutiveErrors: Int, val newestKept: RunAttempt?) {
    companion object {
        val NONE = AttemptFacts(null, 0, null)

        /** How many of the newest attempts of a kind are read to count the errors in a row. */
        const val ATTEMPTS_READ = 100
    }
}

/**
 * The runner's two kinds of attempt, as [History.runnerAttempts] answers them, and the loop's settings: the [sweepHours] and the
 * [intervalSeconds] of the newest DUE attempt that recorded them (null: none did).
 */
data class RunnerAttempts(
    val due: AttemptFacts,
    val sweep: AttemptFacts,
    val sweepHours: Int? = null,
    val intervalSeconds: Int? = null,
) {
    companion object {
        /** No attempt of either kind: a store that has none yet, or that is older than V5. */
        val NONE = RunnerAttempts(AttemptFacts.NONE, AttemptFacts.NONE)
    }
}
