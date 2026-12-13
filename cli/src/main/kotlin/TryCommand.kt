package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckGuidance
import ch.nokillswit.anubis.engine.LazyRepoSource
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackResult
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.report.TextReport
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import java.nio.file.Path

/**
 * `anubis try <pack|check> --repo <path|url> [--packs DIR]` (DESIGN.md §6.1, the authoring loop): runs one pack, or one check on
 * its own, against one repo and prints what came out, without storing or reporting anything. `--packs` reads the packs from a
 * directory (an edited manifest, before it is built in). A pack exits like `anubis run`; a check exits 0, or 3 when it could
 * not measure. After a check that breaks a bound, is unmeasured or could not measure, it prints that check's "how to comply" text
 * ([CheckGuidance]); `anubis run` and the runner's log do not.
 */
internal class TryCommand(private val environment: Environment, private val version: String) : CoreCliktCommand(name = "try") {
    private val id by argument("ID", help = "a pack (buildtime.v0) or a check (ci-durations)")

    private val repo by option("--repo", metavar = "PATH|URL", help = "the repo to try it on").repoRef().required()

    private val packsDir by option("--packs", metavar = "DIR", help = "read the packs from this directory, not the built-in ones")
        .convert { Path.of(it) }

    override fun help(context: Context) =
        "Run one pack, or one check, against one repo and print the result; nothing is stored or reported."

    override fun run() {
        val builtIn = setUp { environment.catalog }
        environment.notes.forEach { echo("anubis: $it", err = true) }
        val dir = packsDir
        val catalog = if (dir == null) builtIn else Catalog(validPacks(dir, builtIn.checks), builtIn.checks)
        val pack = PackId.parse(id)?.takeIf { catalog.pack(it) != null }
        val check = CheckId.parse(id)?.let { checkId -> catalog.checks.firstOrNull { it.id == checkId } }
        when {
            pack != null -> tryPack(catalog, pack)
            check != null -> tryCheck(check)
            else -> throw UsageError(
                "'$id' is neither a pack nor a check; packs: ${catalog.packs.joinToString { it.id.value }.ifEmpty { "none" }}; " +
                    "checks: ${catalog.checks.joinToString { it.id.value }}",
            )
        }
    }

    private fun tryPack(catalog: Catalog, pack: PackId) {
        val plan = Planner(catalog).plan(listOf(repo), listOf(pack))
        val run = environment.assessor(version).run(plan)
        echo(TextReport.render(run), trailingNewline = false)
        run.results.flatMap(::checksToFix).distinct().forEach(::comply)
        val code = ExitCode.of(run.results.map { it.verdict })
        if (code != ExitCode.OK) throw ProgramResult(code)
    }

    private fun tryCheck(check: Check) {
        val context = CheckContext(repo, LazyRepoSource(environment.workspace(), repo))
        val result = environment.runtime.runAll(context, listOf(check)).single()
        echo(TextReport.renderCheck(repo, result), trailingNewline = false)
        if (result.failed) {
            comply(result.check)
            throw ProgramResult(ExitCode.ERROR)
        }
    }

    /** The checks of [result] behind a threshold that breaks or is unmeasured, then those that failed to measure: where to look. */
    private fun checksToFix(result: PackResult): List<CheckId> {
        val unmet = result.thresholds.filter { it.outcome == ThresholdOutcome.BREAKS || it.outcome == ThresholdOutcome.UNMEASURED }
        return (unmet.map { it.threshold.measurement.check } + result.checks.filter { it.failed }.map { it.check }).distinct()
    }

    /** The "how to comply" text of [check] after the report, set off by a blank line; nothing when Anubis ships none. */
    private fun comply(check: CheckId) {
        CheckGuidance.of(check)?.let { echo("\nHow to comply with $check:\n\n${it.trimEnd()}") }
    }
}
