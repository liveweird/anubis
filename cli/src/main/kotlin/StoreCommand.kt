package ch.nokillswit.anubis.cli

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.restrictTo
import java.time.Duration

/** `anubis store prune`: what the user does about the history's size. Nothing here is automatic, and the runner calls none of it. */
internal class StoreCommand(environment: Environment) : CoreCliktCommand(name = "store") {
    init {
        subcommands(StorePruneCommand(environment))
    }

    override fun help(context: Context) = "Look after the history store: prune old runs."

    override fun run() = Unit
}

/**
 * `anubis store prune --older-than DAYS [--yes]` (0.29.0): removes the runs that started more than DAYS days ago (at least
 * [MIN_DAYS]) with their results and everything that hangs off them, in ONE transaction. It always keeps the runs the overview or a
 * baseline still refers to (`Retention.pruneRuns`), so the overview of the pairs does not change (older trend points and links to
 * pruned runs do go), and it never touches `run_attempts` or `known_pairs`. Without `--yes` it only says what it would remove.
 * Exits 0 either way; 2 for a DAYS below [MIN_DAYS]; 3 when the store cannot be reached.
 */
internal class StorePruneCommand(private val environment: Environment) : CoreCliktCommand(name = "prune") {
    private val days by option(
        "--older-than",
        metavar = "DAYS",
        help = "prune runs that started more than DAYS days ago (at least $MIN_DAYS)",
    )
        .int()
        .restrictTo(min = MIN_DAYS)
        .required()

    private val yes by option("--yes", help = "delete them; without it only say what would be deleted").flag()

    private val storeUrl by option("--store-url", metavar = "URL", help = "the history store (jdbc:postgresql://localhost:PORT/DATABASE)")
        .storeUrl()

    override fun help(context: Context) =
        "Delete the runs older than DAYS days, with their results, except those a pair's newest result or a baseline still refers to."

    override fun run() {
        val cutoff = environment.clock.instant().minus(Duration.ofDays(days.toLong()))
        val pruned = fromStore { environment.storeAt(storeUrl).retention.pruneRuns(cutoff, yes) }
        val verb = if (pruned.deleted) "deleted" else "would delete"
        val range = if (pruned.oldest == null) "" else " (started ${pruned.oldest} to ${pruned.newest})"
        echo("$verb ${count(pruned.runs, "run")} with ${count(pruned.results, "result")} and ${count(pruned.findings, "finding")}$range")
        echo("spared ${count(pruned.spared, "run")} older than $days days: $SPARED_BECAUSE")
        if (!pruned.deleted) echo("nothing was deleted: add --yes to delete")
    }

    private fun count(n: Int, noun: String) = if (n == 1) "$n $noun" else "$n ${noun}s"

    private companion object {
        /** The least DAYS: a month of history is always kept. */
        const val MIN_DAYS = 30

        const val SPARED_BECAUSE = "a pair's newest results, a baseline or an acceptance refer to them"
    }
}
