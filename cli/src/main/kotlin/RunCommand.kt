package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.PlanException
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.report.JsonReport
import ch.nokillswit.anubis.report.TextReport
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.choice

/**
 * `anubis run --repo <path|url>… --pack <id>… [--format text|json]`: runs the packs over the repos and prints the report.
 * Local output only (M1-3): nothing goes to Toadie, and nothing is stored. Exits with [ExitCode.of] the verdicts.
 */
internal class RunCommand(private val environment: Environment, private val version: String) : CoreCliktCommand(name = "run") {
    private val repos by option("--repo", metavar = "PATH|URL", help = "a repo to assess; repeat for several")
        .convert { address ->
            try {
                RepoRef.of(address)
            } catch (e: IllegalArgumentException) {
                fail("${e.message}")
            }
        }
        .multiple(required = true)

    private val packs by option("--pack", metavar = "ID", help = "a pack to run, for example tests.v1; repeat for several")
        .convert { id -> PackId.parse(id) ?: fail("'$id' is not a pack id: a lowercase letter or digit, then up to 63 of a-z 0-9 . _ -") }
        .multiple(required = true)

    private val format by option("--format", help = "the report's format").choice("text", "json").default("text")

    override fun help(context: Context) = "Run packs over repos and print the results. Nothing is reported to Toadie or stored yet."

    override fun run() {
        val catalog = try {
            environment.catalog
        } catch (e: IllegalArgumentException) {
            // The catalog's setup refused (an unreadable token file): nothing could be measured.
            throw CliktError("anubis: ${e.message}", e, statusCode = ExitCode.ERROR)
        }
        environment.notes.forEach { echo("anubis: $it", err = true) }
        val plan = try {
            Planner(catalog).plan(repos, packs)
        } catch (expected: PlanException) {
            // A plan error is a usage error, fully described by its message: there is no cause to keep.
            throw UsageError(expected.message)
        }
        val run = Assessor(environment.runtime, version, environment.clock, environment.newRunId).run(plan)
        // Both renderings end with exactly one newline.
        echo(if (format == "json") JsonReport.render(run) + "\n" else TextReport.render(run), trailingNewline = false)
        val code = ExitCode.of(run.results.map { it.verdict })
        if (code != ExitCode.OK) throw ProgramResult(code)
    }
}
