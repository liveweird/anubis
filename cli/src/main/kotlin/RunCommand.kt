package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.engine.PlanException
import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.report.JsonReport
import ch.nokillswit.anubis.report.TextReport
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.ReportSummary
import ch.nokillswit.anubis.toadie.ToadieReport
import ch.nokillswit.anubis.toadie.ToadieUrl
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
import com.github.ajalt.clikt.parameters.types.int
import com.github.ajalt.clikt.parameters.types.restrictTo
import java.nio.file.Path
import java.time.Clock
import java.time.Duration

/**
 * `anubis run`, in three modes:
 * - `--repo <path|url>… --pack <id>…`: runs the packs over the repos and prints the report; nothing goes to Toadie (a 6.9 row
 *   needs the rule key, which only 6.8 gives, DESIGN.md §4.0).
 * - `--all [--pack <id>…] [--targets FILE]`: the advisory sweep (DESIGN.md §5.5): every repo of the targets file (the built-in
 *   one, or FILE), with every pack that is not deprecated unless `--pack` narrows it, in one run; Toadie is never contacted.
 *   `--since-last HOURS` makes it the daily one the runner's loop asks for: it sweeps only when the newest kept sweep started HOURS
 *   or more ago (or none was kept), else it says so in one line and exits 0 having fetched nothing; it needs the store.
 * - `--due [--pack <id>…]`: asks Toadie what is due for the packs (every pack that is not incubating without `--pack`), runs that,
 *   prints the report, keeps the run in the history store, and reports each result to the records it is due to, unless
 *   `--no-report-to-toadie`; each message tells the score's change since the last kept result (M3-2), and each row but a
 *   `NOT_APPLICABLE` one links to its result in the report app (`evidenceUrl`, M3-2b) when the run was kept and `--report-url` or
 *   `ANUBIS_REPORT_URL` names the app (off without it, silently; a URL that is wrong is a `report:` note and an `ERROR`).
 *   Every `--due` run that reaches the store remembers the (rule, pack, entity) pairs 6.8 returned (M2-8, DESIGN.md §7.2), and
 *   `--known-older-than DAYS` adds the known pairs of the polled packs Toadie has given no row-level answer for in DAYS days (M5-2:
 *   the hourly runner's weekly sweep, at most [DueWork.MAX_KNOWN_REPOS] repos a run); a pair Toadie answers a row for is marked tried,
 *   one it accepts a row for reported too, and one whose row says it no longer exists (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`,
 *   `UNKNOWN_ENTITY`, `UNKNOWN_RULE`) is forgotten.
 *
 * Where Toadie, its key, the store and the workspace are comes from the flag, else the `ANUBIS_*` variables, else the built-in place
 * ([Places]).
 *
 * `--due` and `--all` runs that have results are also kept in the history store (M3-1), after the report, unless `--no-store`;
 * a `--due` run is kept BEFORE Toadie is told (M3-2: the store answers the scores to compare with, and a store that fails
 * costs Toadie only the change, never the result). Every run reads the baselines its ratchet thresholds need ([StoreSession]).
 *
 * Exits with [ExitCode.of] the verdicts; a due item that cannot be assessed, a row Toadie refuses or a store that failed counts as
 * an `ERROR`.
 */
internal class RunCommand(private val environment: Environment, private val version: String) : CoreCliktCommand(name = "run") {
    private val repos by option("--repo", metavar = "PATH|URL", help = "a repo to assess; repeat for several").repoRef().multiple()

    private val packs by option("--pack", metavar = "ID", help = "a pack to run, for example tests.v1; repeat for several")
        .packId()
        .multiple()

    private val sweep by option("--all", help = "sweep the targets file with every pack that is not deprecated, reporting nothing").flag()

    private val targetsFile by option("--targets", metavar = "FILE", help = "with --all: the repos to sweep, not the built-in ones")
        .convert { Path.of(it) }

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

    private val toadieKeyFile by option("--toadie-key-file", metavar = "PATH", help = "the file holding the Toadie report key")
        .convert { Path.of(it) }

    private val storeUrl by option("--store-url", metavar = "URL", help = "the history store (jdbc:postgresql://localhost:PORT/DATABASE)")
        .storeUrl()

    private val knownOlderThan by option(
        "--known-older-than",
        metavar = "DAYS",
        help = "with --due: also assess the known pairs Toadie has given no row-level answer for in DAYS days, 0 for every known pair",
    ).int().restrictTo(min = 0)

    private val reportUrl by option("--report-url", metavar = "URL", help = "with --due: the report app's URL, for the evidence links")

    private val sinceLast by option(
        "--since-last",
        metavar = "HOURS",
        help = "with --all: sweep only when the newest kept sweep started HOURS or more ago (or there is none)",
    ).int().restrictTo(min = 1)

    private val noStore by option("--no-store", help = "read no baselines and keep nothing: the history store is not used").flag()

    /**
     * The places the environment names, read on first use: `--help` and `--version` never read them. A run reads them at once (the
     * catalog needs the GitHub token's place), and every `ANUBIS_*` variable that is set is validated then, even one a flag overrides.
     */
    private val places by lazy { setUp { environment.stacks.places() } }

    /** The Toadie of the flags, else of the places; built by a `--due` run only. */
    private val toadie by lazy {
        setUp { environment.stacks.toadie(toadieUrl ?: places.toadieUrl, toadieKeyFile ?: places.toadieKeyFile) }
    }

    private val session by lazy { StoreSession(environment.stacks, storeUrl ?: places.storeUrl, !noStore, ::note) }

    private val format by option("--format", help = "the report's format").choice("text", "json").default("text")

    override fun help(context: Context) =
        "Run packs over repos and print the results; with --due, run what Toadie says is due and report the results to it; " +
            "with --all, sweep the targets file, reporting nothing."

    override fun run() {
        usageProblem()?.let { throw UsageError(it) }
        val targets = if (sweep) sweepTargets(targetsFile) else emptyList()
        val verdicts = if (sweepWaits(sinceLast, session, environment.clock, ::note)) {
            emptyList()
        } else {
            val catalog = setUp { environment.catalog }
            environment.notes.forEach { note(it) }
            when {
                due -> runDue(catalog)
                sweep -> runAll(catalog, targets)
                else -> runLocal(catalog)
            }
        }
        val code = ExitCode.of(verdicts + session.trouble)
        if (code != ExitCode.OK) throw ProgramResult(code)
    }

    /** What is wrong with the flags taken together, or null; the first rule that holds wins. */
    private fun usageProblem(): String? = listOf(
        (due && repos.isNotEmpty()) to "--due takes its repos from Toadie: name no --repo",
        (sweep && due) to "--all and --due are two different runs: name one of them",
        (sweep && repos.isNotEmpty()) to "--all takes its repos from the targets file: name no --repo",
        (targetsFile != null && !sweep) to "--targets goes with --all: it names the file a sweep reads",
        (sinceLast != null && !sweep) to "--since-last goes with --all: it asks whether a sweep is due",
        (noStore && sinceLast != null) to "--since-last reads the last kept sweep from the history store: name no --no-store",
        (!due && !sweep && repos.isEmpty()) to "missing option --repo",
        (!due && !sweep && packs.isEmpty()) to "missing option --pack",
        (!due && noReport) to "--no-report-to-toadie goes with --due: only a --due run reports to Toadie",
        (!due && knownOlderThan != null) to "--known-older-than goes with --due: it names the known pairs a due run adds",
        (noStore && knownOlderThan != null) to "--known-older-than reads the known pairs from the history store: name no --no-store",
    ).firstOrNull { it.first }?.second

    private fun runLocal(catalog: Catalog): List<Verdict> =
        print(assess(plan(catalog, repos, packs), strict = false)).results.map { it.verdict }

    private fun runAll(catalog: Catalog, targets: List<RepoRef>): List<Verdict> {
        val packIds = packs.ifEmpty { catalog.packs.filter { it.status != PackStatus.DEPRECATED }.map { it.id } }.sortedBy { it.value }
        val plan = plan(catalog, targets, packIds)
        note("sweeping ${targets.size} repo(s) with ${packIds.joinToString { it.value }}; nothing goes to Toadie")
        val run = print(assess(plan, strict = false))
        session.keep(run, RunKind.SWEEP)
        return run.results.map { it.verdict }
    }

    private fun plan(catalog: Catalog, repos: List<RepoRef>, packIds: List<PackId>): Plan = try {
        Planner(catalog).plan(repos, packIds)
    } catch (expected: PlanException) {
        // A plan error is a usage error, fully described by its message: there is no cause to keep.
        throw UsageError(expected.message)
    }

    private fun runDue(catalog: Catalog): List<Verdict> {
        packs.firstOrNull { catalog.pack(it) == null }?.let { throw UsageError(Planner(catalog).unknownPack(it)) }
        packs.firstOrNull { id -> packs.count { it == id } > 1 }?.let { throw UsageError("pack $it is named twice") }
        // No ADR can adopt an incubating pack, so Toadie has no rule for it and answers 403: only an explicit --pack polls one.
        // The same 403 comes for an available pack the report key is not bound to (yet): without --pack such a pack is skipped
        // with a line, not an ERROR, unless every pack is refused (then the key is wrong or revoked, and each refusal is a note).
        // An explicit --pack that is refused is always a note.
        val packIds = packs.ifEmpty { catalog.packs.filter { it.status != PackStatus.INCUBATING }.map { it.id } }
        val planner = Planner(catalog)
        val known = KnownPairs(session, environment.clock.instant(), knownOlderThan, !noStore)
        // What cannot be polled or assessed is a note, which makes the run an ERROR; the rest of the due work still runs.
        val polled = DueWork.poll(toadie, planner, packIds, skipUnbound = packs.isEmpty())
        val work = known.join(polled, planner)
        announce(work, known, packIds, ::note)
        val run = print(assess(work.plan, strict = true))
        // Kept first: the store answers each score's predecessor for the message. Trouble there is a note and an ERROR, and
        // Toadie still has its rows, without the change.
        val kept = session.keep(run, RunKind.DUE)
        val reporting = !noReport && run.results.isNotEmpty()
        val links = if (reporting) ReportLinks.of(reportUrl ?: places.reportUrl, ::note) else ReportLinks.OFF
        // A link points at the stored run, so a run that was not kept has none.
        val summary = if (reporting) {
            ToadieReport.report(toadie, run, work.targets, kept?.previous.orEmpty(), links.links.takeIf { kept != null })
        } else {
            null
        }
        summary?.let {
            tell(it, ::note)
            known.learn(it)
        }
        known.line()?.let { note(it) }
        val trouble = work.notes.isNotEmpty() || known.unassessable.isNotEmpty() || summary?.failed == true || links.wrong
        return run.results.map { it.verdict } + listOfNotNull(Verdict.ERROR.takeIf { trouble })
    }

    /** The run of [plan], its ratchets judged against the store's baselines; [strict] (`--due`): no store means `UNMEASURED`. */
    private fun assess(plan: Plan, strict: Boolean): Run = environment.assessor(version).run(plan, session.baselines(plan, strict))

    /** Prints the report; both renderings end with exactly one newline. */
    private fun print(run: Run): Run {
        echo(if (format == "json") JsonReport.render(run) + "\n" else TextReport.render(run), trailingNewline = false)
        return run
    }

    private fun note(text: String) = echo("anubis: $text", err = true)

    companion object {
        /** The user's Toadie stack (DESIGN.md §4.2, "Where it runs"). */
        const val DEFAULT_TOADIE_URL = "http://localhost:8081"
    }
}

/** What the poll and the known pairs have to say before the run: the packs skipped, what cannot be assessed, an empty plan. */
private fun announce(work: DueWork, known: KnownPairs, packIds: List<PackId>, note: (String) -> Unit) {
    work.unbound.forEach { note("toadie: $it: skipped, the report key is not bound to it (bind it in Toadie to report it)") }
    work.notes.forEach { note("toadie: $it") }
    known.unassessable.forEach { note("known pairs: $it") }
    if (work.plan.repos.isEmpty()) note("toadie: nothing is due for ${(packIds - work.unbound.toSet()).joinToString()}")
}

/** How many results Toadie stored, and a line for each row it did not simply store. */
private fun tell(summary: ReportSummary, note: (String) -> Unit) {
    note("toadie: ${summary.stored} result(s) stored")
    summary.lines.forEach { note("toadie: $it") }
}

/**
 * Whether `--since-last` ([hours], null without it) says the sweep is not made now: the newest kept sweep started under that many
 * hours ago (one `sweep:` note says when), or the store could not say (its `store:` note is said and the run is an `ERROR`: a sweep
 * that could not be kept is not made blind). Decided before anything is fetched: the catalog is not even built.
 */
private fun sweepWaits(hours: Int?, session: StoreSession, clock: Clock, note: (String) -> Unit): Boolean {
    if (hours == null) return false
    val last = session.newestRunStart(RunKind.SWEEP)
    val recent = last != null && Duration.between(last, clock.instant()) < Duration.ofHours(hours.toLong())
    if (recent) note("sweep: the last kept sweep started $last, under $hours hours ago; skipped")
    return recent || session.trouble.isNotEmpty()
}
