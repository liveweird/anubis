package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.model.Verdict

/**
 * The exit codes of `anubis`. A run exits with the worst verdict it produced, by the same rule as a pack's verdict: a known
 * failure outranks an error.
 */
object ExitCode {
    /** Done; every result is `PASS` or `NOT_APPLICABLE` (or help and version were printed). */
    const val OK = 0

    /** At least one result is `FAIL`; for `anubis validate`, at least one problem. */
    const val FAIL = 1

    /** The command line is wrong (the `scripts/gates.sh` convention). */
    const val USAGE = 2

    /** No result is `FAIL`, and at least one is `ERROR`: something could not be measured. */
    const val ERROR = 3

    fun of(verdicts: Collection<Verdict>): Int = when {
        Verdict.FAIL in verdicts -> FAIL
        Verdict.ERROR in verdicts -> ERROR
        else -> OK
    }
}
