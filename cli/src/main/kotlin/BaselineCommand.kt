package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.store.StoredBaseline
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required

/**
 * `anubis baseline list|accept` (DESIGN.md Q15): what the user does about a ratchet's baseline. A kept run moves a baseline only to a
 * strictly better value; after a justified regression (a new, explained suppression) the user re-accepts it here, with a reason, and
 * the store writes the acceptance down.
 */
internal class BaselineCommand(environment: Environment) : CoreCliktCommand(name = "baseline") {
    init {
        subcommands(BaselineListCommand(environment), BaselineAcceptCommand(environment))
    }

    override fun help(context: Context) = "Show the ratchet baselines the store holds, or re-accept one after a justified regression."

    override fun run() = Unit
}

/** The store of the flag, else of the environment's places; a wrong environment is an `ERROR` ([setUp]). */
private fun Environment.storeAt(url: StoreUrl?): Store = stacks.store(url ?: setUp { stacks.places() }.storeUrl)

/**
 * `anubis baseline list [--repo URL] [--pack ID]`: after a header, one line per baseline: repo, pack, check, measurement, value, when
 * it was set (UTC) and by what, `run <id>` or `acceptance: <reason>`. Exits 0, also with nothing to show; 3 when the store cannot be read.
 */
internal class BaselineListCommand(private val environment: Environment) : CoreCliktCommand(name = "list") {
    private val repo by option("--repo", metavar = "URL", help = "only this repo's baselines").repoRef()

    private val pack by option("--pack", metavar = "ID", help = "only this pack's baselines, for example conventions.v1").packId()

    private val storeUrl by option("--store-url", metavar = "URL", help = "the history store (jdbc:postgresql://localhost:PORT/DATABASE)")
        .storeUrl()

    override fun help(context: Context) =
        "List the baselines of the ratchets: value, when it was set, and whether a run or an acceptance did."

    override fun run() {
        val baselines = fromStore { environment.storeAt(storeUrl).storedBaselines(repo?.address, pack) }
        if (baselines.isEmpty()) {
            echo("no baselines")
            return
        }
        val rows = listOf(listOf("REPO", "PACK", "CHECK", "MEASUREMENT", "VALUE", "SET", "BY")) + baselines.map {
            listOf(
                it.repo, it.pack.value, it.measurement.check.value, it.measurement.name, it.value.plain(), it.setAt.toString(),
                setBy(it),
            )
        }
        val widths = rows.first().indices.map { column -> rows.map { it[column].length }.max() }
        rows.forEach { row -> echo(row.mapIndexed { column, cell -> cell.padEnd(widths[column]) }.joinToString("  ").trimEnd()) }
    }

    /** What set the baseline: the run, or the acceptance with its reason on one line. */
    private fun setBy(baseline: StoredBaseline): String {
        val reason = baseline.acceptedBecause
        return if (reason == null) "run ${baseline.runId}" else "acceptance: ${reason.replace(WHITESPACE, " ")}"
    }
}

private val WHITESPACE = Regex("\\s+")

/**
 * `anubis baseline accept --repo URL --pack ID --check ID --measurement NAME --value N --reason TEXT`: sets the baseline of a ratchet to
 * the value of that measurement in the newest kept result of the repo and pack, and records the acceptance with its reason, in one
 * transaction. `--value` is the value the user reviewed: when a run has kept another since, nothing is written. Exits 0 when
 * accepted; 2 for a blank reason or one over 500 characters, a `--value` that is no number, a pack Anubis does not have, or a
 * measurement the pack puts no ratchet on; 3 when there is nothing to accept (no kept result, no such measurement in it, a newest
 * value other than `--value`, a newest value that is not worse than the baseline) or the store cannot be reached.
 */
internal class BaselineAcceptCommand(private val environment: Environment) : CoreCliktCommand(name = "accept") {
    private val repo by option("--repo", metavar = "URL", help = "the repo whose baseline is accepted").repoRef().required()

    private val pack by option("--pack", metavar = "ID", help = "the pack, with its version: conventions.v1").packId().required()

    private val check by option("--check", metavar = "ID", help = "the check that measures it, for example suppressions")
        .convert { id -> CheckId.parse(id) ?: fail("'$id' is not a check id: a lowercase letter or digit, then up to 63 of a-z 0-9 . _ -") }
        .required()

    private val measurement by option("--measurement", metavar = "NAME", help = "the ratcheted measurement, for example count").required()

    private val value by option("--value", metavar = "N", help = "the newest kept value you reviewed; refused if a run has kept another")
        .convert { raw -> raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail("'$raw' is not a number") }
        .required()

    private val reason by option("--reason", metavar = "TEXT", help = "why the regression is justified (at most 500 characters)").required()

    private val storeUrl by option("--store-url", metavar = "URL", help = "the history store (jdbc:postgresql://localhost:PORT/DATABASE)")
        .storeUrl()

    override fun help(context: Context) =
        "Accept the newest kept value of a ratcheted measurement (the one you reviewed: --value) as its baseline after a justified " +
            "regression, recording why."

    override fun run() {
        val acceptance = acceptance()
        requireRatchet(acceptance.measurement)
        when (val outcome = fromStore { environment.storeAt(storeUrl).accept(acceptance, environment.clock.instant()) }) {
            is AcceptanceOutcome.Refused -> throw CliktError("anubis: ${outcome.why}", statusCode = ExitCode.ERROR)
            is AcceptanceOutcome.Accepted -> echo(
                "baseline accepted: ${acceptance.repo} ${acceptance.pack} ${acceptance.measurement}: " +
                    "${outcome.oldValue.plainOrNone()} -> ${outcome.newValue.plain()} " +
                    "(result ${outcome.resultId}, run ${outcome.runId})",
            )
        }
    }

    /** What was asked for, or a usage error: a measurement name that is none, a reason that says nothing or is too long. */
    private fun acceptance(): BaselineAcceptance = try {
        BaselineAcceptance(repo.address, pack, MeasurementRef(check, measurement), value, reason.trim())
    } catch (expected: IllegalArgumentException) {
        // The refusal is fully described by its message: there is no cause to keep.
        throw UsageError(expected.message)
    }

    /** The pack must be one Anubis has and put a ratchet on [ref]: only a ratchet has a baseline to accept. */
    private fun requireRatchet(ref: MeasurementRef) {
        val catalog = setUp { environment.catalog }
        val known = catalog.pack(pack) ?: throw UsageError(Planner(catalog).unknownPack(pack))
        val ratchets = known.thresholds.filter { it.bound is Bound.Ratchet }.map { it.measurement }
        if (ref !in ratchets) {
            throw UsageError("pack $pack has no ratchet on $ref; its ratchets: ${ratchets.joinToString().ifEmpty { "none" }}")
        }
    }
}
