package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Assessor
import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.engine.PlanException
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.report.JsonReport
import ch.nokillswit.anubis.report.TextReport
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.ToadieReport
import ch.nokillswit.anubis.toadie.ToadieUrl
import com.github.ajalt.clikt.core.CliktError
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.CoreCliktCommand
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.options.convert
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.types.choice
import java.nio.file.Path

/**
 * `anubis run`, in two modes:
 * - `--repo <path|url>… --pack <id>…`: runs the packs over the repos and prints the report; nothing goes to Toadie (a 6.9 row
 *   needs the rule key, which only 6.8 gives, DESIGN.md §4.0).
 * - `--due [--pack <id>…]`: asks Toadie what is due for the packs (every pack without `--pack`), runs that, prints the report
 *   and reports each result to the records it is due to, unless `--no-report-to-toadie`.
 *
 * Exits with [ExitCode.of] the verdicts; a due item that cannot be assessed or a row Toadie refuses counts as an `ERROR`.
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
        .multiple()

    private val packs by option("--pack", metavar = "ID", help = "a pack to run, for example tests.v1; repeat for several")
        .convert { id -> PackId.parse(id) ?: fail("'$id' is not a pack id: a lowercase letter or digit, then up to 63 of a-z 0-9 . _ -") }
        .multiple()

    private val due by option("--due", help = "assess what Toadie says is due for the packs, and report the results to it").flag()

    private val noReport by option("--no-report-to-toadie", help = "with --due: ask Toadie what is due, but report nothing").flag()

    private val toadieUrl by option("--toadie-url", metavar = "URL", help = "Toadie's base URL (https, or http on this machine)")
        .convert { raw ->
            try {
                ToadieUrl.parse(raw)
            } catch (e: IllegalArgumentException) {
                fail("${e.message}")
            }
        }
        .default(DEFAULT_TOADIE_URL)

    private val toadieKeyFile by option("--toadie-key-file", metavar = "PATH", help = "the file holding the Toadie report key")
        .convert { Path.of(it) }
        .default(Environment.DEFAULT_TOADIE_KEY_FILE)

    private val format by option("--format", help = "the report's format").choice("text", "json").default("text")

    override fun help(context: Context) =
        "Run packs over repos and print the results; with --due, run what Toadie says is due and report the results to it."

    override fun run() {
        if (due && repos.isNotEmpty()) throw UsageError("--due takes its repos from Toadie: name no --repo")
        if (!due && repos.isEmpty()) throw UsageError("missing option --repo")
        if (!due && packs.isEmpty()) throw UsageError("missing option --pack")
        if (!due && noReport) throw UsageError("--no-report-to-toadie goes with --due: a --repo run never reports")
        val catalog = setUp { environment.catalog }
        environment.notes.forEach { note(it) }
        val verdicts = if (due) runDue(catalog) else runLocal(catalog)
        val code = ExitCode.of(verdicts)
        if (code != ExitCode.OK) throw ProgramResult(code)
    }

    private fun runLocal(catalog: Catalog): List<Verdict> {
        val plan = try {
            Planner(catalog).plan(repos, packs)
        } catch (expected: PlanException) {
            // A plan error is a usage error, fully described by its message: there is no cause to keep.
            throw UsageError(expected.message)
        }
        return print(assess(plan)).results.map { it.verdict }
    }

    private fun runDue(catalog: Catalog): List<Verdict> {
        packs.firstOrNull { catalog.pack(it) == null }?.let { throw UsageError(Planner(catalog).unknownPack(it)) }
        packs.firstOrNull { id -> packs.count { it == id } > 1 }?.let { throw UsageError("pack $it is named twice") }
        val packIds = packs.ifEmpty { catalog.packs.map { it.id } }
        val toadie = setUp { environment.toadie(toadieUrl, toadieKeyFile) }
        // What cannot be polled or assessed is a note, which makes the run an ERROR; the rest of the due work still runs.
        val work = DueWork.poll(toadie, Planner(catalog), packIds)
        work.notes.forEach { note("toadie: $it") }
        if (work.plan.repos.isEmpty()) note("toadie: nothing is due for ${packIds.joinToString()}")
        val run = print(assess(work.plan))
        val summary = if (noReport || run.results.isEmpty()) null else ToadieReport.report(toadie, run, work.targets)
        summary?.let {
            note("toadie: ${it.stored} result(s) stored")
            it.lines.forEach { line -> note("toadie: $line") }
        }
        val trouble = work.notes.isNotEmpty() || summary?.failed == true
        return run.results.map { it.verdict } + listOfNotNull(Verdict.ERROR.takeIf { trouble })
    }

    private fun assess(plan: Plan): Run = Assessor(environment.runtime, version, environment.clock, environment.newRunId).run(plan)

    /** Prints the report; both renderings end with exactly one newline. */
    private fun print(run: Run): Run {
        echo(if (format == "json") JsonReport.render(run) + "\n" else TextReport.render(run), trailingNewline = false)
        return run
    }

    private fun note(text: String) = echo("anubis: $text", err = true)

    /** Builds what a run needs; a refusal (an unreadable key or token file) is an `ERROR`: nothing could be measured. */
    private fun <T> setUp(build: () -> T): T = try {
        build()
    } catch (e: IllegalArgumentException) {
        throw CliktError("anubis: ${e.message}", e, statusCode = ExitCode.ERROR)
    }

    companion object {
        /** The user's Toadie stack (DESIGN.md §4.2, "Where it runs"). */
        const val DEFAULT_TOADIE_URL = "http://localhost:8081"
    }
}
