package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.checks.JobTimeOuts.Reading
import ch.nokillswit.anubis.github.AttemptJob
import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.plain
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** The rules a [CiFlakeRate] reads by: those `tests.v1` bars, which no change may move, and the next version's. */
enum class FlakeRules(val checkId: CheckId) {
    V1(CheckId("flake-rate")),
    V2(CheckId("flake-rate-v2")),
}

/**
 * How often the default branch's CI fails for a commit it also passes (DESIGN.md M2-5b): the flake rate. The window: each of
 * `ci.yml`, `e2e.yml` and `quality.yml` gives its newest [RUNS_PER_WORKFLOW] completed runs on the default branch, of which those
 * count that the branch itself triggered (a push, a schedule, a manual run: never a pull request) in the last [WINDOW_DAYS] days
 * and that ended in `success`, `failure` or `timed_out` (a cancelled or skipped run says nothing about its commit).
 *
 * A run is flaky when it **passed on a re-run** (it ended in `success` on a later attempt, and a job of an earlier attempt had
 * failed: a re-run of a cancelled attempt is not a flake) or **passed on a later run** (it failed, and a later run of the same
 * workflow passed on the same commit: the nightly nobody re-runs). A pass followed by a failure on one commit is not counted: the
 * world changed, and that is a failure to act on. GitHub does not say why a job failed, so a registry or network outage counts
 * like a flaky test; each finding names the job and its first failed step. Not seen: a job cut by its time-out (GitHub concludes
 * it `cancelled`), a test that passed on a retry inside one run, and every pull request.
 *
 * Measurements: `flake_pct` (flaky runs of counted runs; left out, with a finding, when fewer than [MIN_RUNS] were counted:
 * nothing measured is never a pass), `flaky_runs`, `passed_on_rerun`, `passed_on_later_run`, `failed_runs` (every counted run
 * whose latest attempt failed) and `runs_considered`. Requests: one listing per workflow and one look at the attempts of each run
 * that passed on a re-run, at most [MAX_LOOKUPS] (more is an `ERROR` before any is sent). A flaky run is one `MEDIUM` finding,
 * newest first, at most [DocFindings.CAP] of them and one line for the rest.
 *
 * The same reading under the [FlakeRules.V2] rules is `flake-rate-v2`, the check of `tests.v2`; what `tests.v1` bars never moves
 * (it is available, DESIGN.md §5.3), so the two ids are two checks and [FlakeRules.V1] is exactly what is written above. V2 differs
 * in three ways.
 *
 * **Only tests count.** A run that failed and then passed is flaky when a step that runs tests failed ([TestSteps], by the step's
 * name); one that broke only elsewhere (an image build, a download, a scan) is `flaky_elsewhere` and a `LOW` finding that names the
 * step, and not part of `flake_pct`. So a failed run that passed on a later run has its jobs looked into as well.
 *
 * **A time-out is a failure.** A job cancelled after it ran for as long as its `timeout-minutes` (read from the workflow at the run's
 * commit, [JobTimeOuts]) broke at the step that was running; a cancellation that is no time-out, a newer push's, is no failure; a
 * time-out that cannot be read is a `LOW` finding and no failure. The workflow reads go to the newest runs first, so it is the
 * oldest whose time-out stays unread when the reads run out.
 *
 * **Over [MAX_LOOKUPS] looks is no `ERROR`.** The newest [MAX_LOOKUPS] runs that passed on a re-run or on a later run are looked into,
 * and the rate is read over the runs from the oldest of them on, so none it counts is counted as clean unseen; the older ones are
 * `runs_unlooked` and a `LOW` finding. When that cut leaves under [MIN_WINDOW_DAYS] days (provisional), `flake_pct` is not measured,
 * with a finding: a few busy days of re-runs of cancelled runs must not push the older flakes out of a rate that then passes.
 *
 * V2's measurements are V1's and `flaky_elsewhere`, `passed_after_timeout` (the flaky runs a time-out made so), `timeouts_unread`
 * (cancelled jobs whose limit could not be read), `runs_unlooked` and `window_days` (how far back the rate reads, in days to a tenth:
 * [WINDOW_DAYS], unless a listing was cut short of it or the runs to look into were too many).
 */
class CiFlakeRate(
    private val github: GitHub,
    private val clock: Clock,
    private val rules: FlakeRules = FlakeRules.V1,
) : Check {
    override val id = rules.checkId
    override val kind = CheckKind.TOOL
    override val measures = if (rules == FlakeRules.V1) MEASURES else MEASURES + MEASURES_V2

    override fun run(context: CheckContext): CheckOutcome {
        val repo = GitHubRepo.of(context.repo.address)
            ?: return CheckOutcome.failed("${context.repo.address} is not a github.com repository")
        val branch = github.defaultBranch(repo)
        val since = clock.instant().minus(Duration.ofDays(WINDOW_DAYS))
        val windows = WORKFLOWS.mapNotNull { workflow ->
            github.completedRuns(repo, workflow, branch, RUNS_PER_WORKFLOW)?.let { Window.of(workflow, it, branch, since) }
        }
        val asks = windows.flatMap { it.asks(rules) }.sortedWith(ORDER.reversed())
        val unlooked = asks.size - MAX_LOOKUPS
        // The newest run a cut listing reached back to: the rate cannot read further back than the shortest of them.
        val listing = windows.mapNotNull { it.reachedTo }.maxOrNull()
        return when {
            windows.isEmpty() -> failed("none of ${WORKFLOWS.joinToString()} exists on $branch")
            unlooked <= 0 -> measure(repo, branch, windows, Reach(0, daysBack(listing)))
            rules == FlakeRules.V1 -> failed(
                "${asks.size} runs on $branch passed on a re-run in the last $WINDOW_DAYS days, " +
                    "over the $MAX_LOOKUPS the check looks into",
            )
            else -> {
                // The newest MAX_LOOKUPS are looked into: the runs from the oldest of them on are all looked into.
                val oldest = asks[MAX_LOOKUPS - 1]
                val reached = if (listing != null && listing.isAfter(oldest.createdAt)) listing else oldest.createdAt
                measure(repo, branch, windows.map { it.from(oldest) }, Reach(unlooked, daysBack(reached)))
            }
        }
    }

    /** The days from [from] to now, to a tenth; [WINDOW_DAYS] when nothing cut the window short ([from] null). */
    private fun daysBack(from: Instant?): Double =
        from?.let { Math.round(Duration.between(it, clock.instant()).toMillis() * TENTHS / MILLIS_A_DAY) / TENTHS }
            ?: WINDOW_DAYS.toDouble()

    private fun measure(repo: GitHubRepo, branch: String, windows: List<Window>, reach: Reach): CheckOutcome {
        val looked = windows.map { window -> Looked(window, window.asks(rules).associateWith { github.attemptJobs(repo, it.id) }) }
        val tally = when (rules) {
            FlakeRules.V1 -> Tally(branch, emptyMap(), null)
            FlakeRules.V2 -> Tally(branch, timeOuts(repo, looked), reach)
        }
        return tally.apply { looked.forEach { add(it.window, it.attempts) } }.outcome()
    }

    /**
     * The time-outs of the runs looked into with no failed test step (a run with one is flaky already), read newest run first
     * across the workflows: the reads are bounded, and the runs left unread when they run out are the oldest.
     */
    private fun timeOuts(repo: GitHubRepo, looked: List<Looked>): Map<CompletedRun, Reading> {
        val reader = JobTimeOuts(github, repo)
        return looked.flatMap { (window, attempts) -> attempts.map { (run, jobs) -> Asked(window, run, earlierJobs(run, jobs)) } }
            .filter { asked -> failedJobs(asked.earlier).none { BrokenJob.failed(it).inTests } }
            .sortedWith(compareByDescending<Asked> { it.run.createdAt }.thenByDescending { it.run.id })
            .associate { it.run to reader.read(it.window.path, it.run.headSha, it.earlier) }
    }

    /** A window and the attempts of its runs looked into. */
    private data class Looked(val window: Window, val attempts: Map<CompletedRun, AttemptJobs>)

    /** A run looked into, the [window] it is of and the jobs of its [earlier] attempts, before the pass. */
    private class Asked(val window: Window, val run: CompletedRun, val earlier: List<AttemptJob>)

    private fun failed(reason: String) = CheckOutcome.failed(reason, CiSamples.PROVENANCE)

    /** How far a v2 reading reaches: the [unlooked] runs it left out, and the [days] back the rate reads. */
    private class Reach(val unlooked: Int, val days: Double)

    /** What v2 adds to an outcome: its [measurements] and the [findings] on the runs it left unlooked. */
    private class Added(val measurements: List<Measurement>, val findings: List<Finding>)

    /**
     * The counted runs of one workflow, oldest first, and [reachedTo]: when its listing was cut short of the window, the oldest run
     * the listing holds (null when it reached back to the window's start).
     */
    private class Window(val workflow: String, val runs: List<CompletedRun>, val reachedTo: Instant?) {
        val path get() = "$DIRECTORY/$workflow"

        /** Whether the listing was cut short of the window. */
        val cut get() = reachedTo != null

        /** The runs that ended well on a later attempt: each costs one look at its attempts. */
        private val reruns get() = runs.filter { it.conclusion == SUCCESS && it.attempt > 1 }

        /** The runs whose attempts the [rules] look into: those that passed on a re-run, and for v2 those that passed on a later run. */
        fun asks(rules: FlakeRules) = if (rules == FlakeRules.V1) reruns else reruns + runs.filter { laterPass(it) != null }

        /** The later run of this workflow that passed on the commit [run] failed on. */
        fun laterPass(run: CompletedRun): CompletedRun? = runs.takeIf { run.conclusion in FAILED }
            ?.firstOrNull { it.headSha == run.headSha && it.conclusion == SUCCESS && ORDER.compare(it, run) > 0 }

        /** The runs from [oldest] on (the order of [ORDER]): the ones a look at the newest runs reaches. */
        fun from(oldest: CompletedRun) = Window(workflow, runs.filter { ORDER.compare(it, oldest) >= 0 }, reachedTo)

        fun note(severity: Severity, message: String) = Finding(path, null, severity, message)

        companion object {
            fun of(workflow: String, listed: List<CompletedRun>, branch: String, since: Instant): Window {
                val own = listed.filter { it.headBranch == branch && it.event in EVENTS && !it.createdAt.isBefore(since) }
                val counted = own.filter { it.conclusion == SUCCESS || it.conclusion in FAILED }
                // A full page whose oldest run is still inside the window: the window's older runs were not listed.
                val cut = listed.size >= RUNS_PER_WORKFLOW && listed.none { it.createdAt.isBefore(since) }
                return Window(workflow, counted.sortedWith(ORDER), listed.minOfOrNull { it.createdAt }.takeIf { cut })
            }
        }
    }

    /** One repo's count, built window by window. */
    private class Tally(
        private val branch: String,
        private val timeOuts: Map<CompletedRun, Reading>,
        private val reach: Reach?,
    ) {
        private val flaky = mutableListOf<Pair<CompletedRun, Finding>>()
        private val notes = mutableListOf<Finding>()
        private val workflows = mutableListOf<String>()
        private var counted = 0
        private var failedRuns = 0
        private var onRerun = 0
        private var elsewhere = 0
        private var afterTimeOut = 0
        private var unread = 0

        fun add(window: Window, attempts: Map<CompletedRun, AttemptJobs>) {
            workflows += window.workflow
            counted += window.runs.size
            failedRuns += window.runs.count { it.conclusion in FAILED }
            window.runs.forEach { run ->
                val jobs = attempts[run]
                when {
                    jobs == null -> later(window, run)
                    reach == null -> rerun(window, run, jobs)
                    else -> looked(window, run, jobs)
                }
            }
            if (window.cut) {
                val message = "the newest $RUNS_PER_WORKFLOW completed runs do not reach back $WINDOW_DAYS days; " +
                    "the runs before them are not counted"
                notes += window.note(Severity.LOW, message)
            }
        }

        /** V1's reading of a run that passed on a re-run: flaky when any job of an earlier attempt failed. */
        private fun rerun(window: Window, run: CompletedRun, attempts: AttemptJobs) {
            val failed = failedJobs(earlierJobs(run, attempts))
            if (failed.isNotEmpty()) {
                onRerun++
                val names = BrokenJob.names(failed.map(BrokenJob::failed))
                flaky += run to window.note(Severity.MEDIUM, "${onAttempt(run)}; failed before: $names")
            } else if (attempts.total > attempts.jobs.size) {
                notes += window.note(Severity.LOW, "run ${run.id}: ${read(attempts)} and none of them failed; it is not counted as flaky")
            }
        }

        /** V1's reading of a run that failed: flaky when a later one passed. (V2 has looked into those: [looked].) */
        private fun later(window: Window, run: CompletedRun) {
            window.laterPass(run)?.let { flaky += run to window.note(Severity.MEDIUM, onLaterRun(run, it)) }
        }

        /** V2's reading of a run that passed on a re-run or on a later run: flaky when what broke before it passed ran tests. */
        private fun looked(window: Window, run: CompletedRun, attempts: AttemptJobs) {
            val failed = failedJobs(earlierJobs(run, attempts)).map(BrokenJob::failed)
            val timeOut = timeOuts[run] ?: NOTHING_READ
            val broke = failed + timeOut.cut.map(BrokenJob::timedOut)
            val pass = window.laterPass(run)
            val what = (if (pass == null) onAttempt(run) else onLaterRun(run, pass)) + "; failed before: ${BrokenJob.names(broke)}"
            when {
                broke.any { it.inTests } -> {
                    if (pass == null) onRerun++
                    if (failed.none { it.inTests }) afterTimeOut++
                    flaky += run to window.note(Severity.MEDIUM, what)
                }
                broke.isNotEmpty() || pass != null -> {
                    elsewhere++
                    notes += window.note(Severity.LOW, "$what; no step that runs tests is known to have failed: not in flake_pct")
                }
            }
            if (broke.none { it.inTests } && attempts.total > attempts.jobs.size) {
                notes += window.note(Severity.LOW, "run ${run.id}: ${read(attempts)} and no test failed in them; it is not in flake_pct")
            }
            if (timeOut.unread.isNotEmpty()) {
                unread += timeOut.unread.size
                val message = "run ${run.id}: ${timeOut.unread.size} job(s) were cancelled after they ran, and whether a time-out cut " +
                    "them cannot be read (${timeOut.unread.joinToString("; ")}); they are not counted as time-outs"
                notes += window.note(Severity.LOW, message)
            }
        }

        private fun read(attempts: AttemptJobs) = "${attempts.jobs.size} of the ${attempts.total} jobs of its attempts were read"

        fun outcome(): CheckOutcome {
            val short = reach?.takeIf { it.unlooked > 0 && it.days < MIN_WINDOW_DAYS }
            val measured = counted >= MIN_RUNS && short == null
            val rate = if (measured) listOf(lower("flake_pct", flaky.size * PERCENT / counted, "pct")) else emptyList()
            val tooFew = when {
                measured -> emptyList()
                short != null -> listOf(Finding(DIRECTORY, null, Severity.LOW, shortMessage(short)))
                else -> {
                    val message = "$counted run(s) of ${workflows.joinToString()} on $branch in the last $WINDOW_DAYS days " +
                        "ended in success or failure; a rate needs $MIN_RUNS: flake_pct is not measured"
                    listOf(Finding(DIRECTORY, null, Severity.LOW, message))
                }
            }
            val counts = listOf(
                lower("flaky_runs", flaky.size.toDouble()),
                lower("passed_on_rerun", onRerun.toDouble()),
                lower("passed_on_later_run", (flaky.size - onRerun).toDouble()),
                lower("failed_runs", failedRuns.toDouble()),
                Measurement("runs_considered", counted.toDouble(), COUNT, Direction.HIGHER_IS_BETTER),
            )
            // Up to one a counted run (300): the newest 50, then "and N more" (the store keeps 200 findings a result).
            val newestFirst = DocFindings.capped(flaky.sortedWith { a, b -> ORDER.compare(b.first, a.first) }.map { it.second })
            val more = if (reach == null) Added(emptyList(), emptyList()) else extras(reach)
            return CheckOutcome(rate + counts + more.measurements, tooFew + more.findings + newestFirst + notes, CiSamples.PROVENANCE)
        }

        private fun shortMessage(reach: Reach) =
            "the ${reach.unlooked + MAX_LOOKUPS} runs that passed on a re-run or a later run in the last $WINDOW_DAYS days, of which the " +
                "newest $MAX_LOOKUPS were looked into, reach back ${reach.days.plain()} day(s) only, under the $MIN_WINDOW_DAYS_SHOWN " +
                "a rate needs: flake_pct is not measured"

        /** What v2 adds: the measurements, and the note on the runs it left unlooked. */
        private fun extras(reach: Reach): Added {
            val measurements = listOf(
                lower("flaky_elsewhere", elsewhere.toDouble()),
                lower("passed_after_timeout", afterTimeOut.toDouble()),
                lower("timeouts_unread", unread.toDouble()),
                lower("runs_unlooked", reach.unlooked.toDouble()),
                Measurement("window_days", reach.days, "days", Direction.HIGHER_IS_BETTER),
            )
            val findings = if (reach.unlooked == 0) {
                emptyList()
            } else {
                val message = "${reach.unlooked} run(s) that passed on a re-run or a later run, older than the newest $MAX_LOOKUPS, " +
                    "were not looked into: flake_pct reads the runs of the last ${reach.days.plain()} day(s) only"
                listOf(Finding(DIRECTORY, null, Severity.LOW, message))
            }
            return Added(measurements, findings)
        }

        private fun lower(name: String, value: Double, unit: String = COUNT) = Measurement(name, value, unit, Direction.LOWER_IS_BETTER)
    }

    companion object {
        /** The check `tests.v1` bars: [FlakeRules.V1]. */
        val ID = FlakeRules.V1.checkId

        /** The check `tests.v2` bars: [FlakeRules.V2]. */
        val ID_V2 = FlakeRules.V2.checkId

        /** A run counts when it was created in the last so many days. */
        const val WINDOW_DAYS = 30L

        /** The most completed runs one request lists for a workflow (GitHub's page): a busier workflow is counted by its newest. */
        const val RUNS_PER_WORKFLOW = 100

        /** One flaky run in twenty is 5%: over fewer runs a single flake decides the rate, so it is not measured. */
        const val MIN_RUNS = 20

        /** The most runs whose attempts are looked into, one request each (the family's busiest repo had 10 in 30 days). */
        const val MAX_LOOKUPS = 40

        /** The days a v2 rate must read back when the runs to look into were too many (provisional, the user confirms). */
        const val MIN_WINDOW_DAYS = 7.0
        private const val MIN_WINDOW_DAYS_SHOWN = 7
        private const val TENTHS = 10.0
        private const val MILLIS_A_DAY = 86_400_000.0
        private val NOTHING_READ = Reading(emptyList(), emptyList())
        private val MEASURES =
            setOf("flake_pct", "flaky_runs", "passed_on_rerun", "passed_on_later_run", "failed_runs", "runs_considered")
        private val MEASURES_V2 = setOf("flaky_elsewhere", "passed_after_timeout", "timeouts_unread", "runs_unlooked", "window_days")
        private val WORKFLOWS = CiSamples.DEFAULT_WORKFLOWS
        private val EVENTS = setOf("push", "schedule", "workflow_dispatch")
        private val FAILED = setOf("failure", "timed_out")
        private const val SUCCESS = "success"
        private const val DIRECTORY = ".github/workflows"
        private const val COUNT = "count"
        private const val PERCENT = 100.0
        private const val SHA_SHOWN = 7
        private val ORDER = compareBy<CompletedRun>({ it.createdAt }, { it.id })

        private fun commit(run: CompletedRun) = run.headSha.take(SHA_SHOWN)

        private fun onAttempt(run: CompletedRun) = "run ${run.id} (${commit(run)}) passed on attempt ${run.attempt}"

        private fun onLaterRun(run: CompletedRun, pass: CompletedRun) =
            "run ${run.id} (${commit(run)}) failed; run ${pass.id} passed later on the same commit"

        /** The jobs of the attempts before the one [run] passed on: all of them when it failed. */
        private fun earlierJobs(run: CompletedRun, attempts: AttemptJobs) =
            attempts.jobs.filter { it.attempt < run.attempt || run.conclusion in FAILED }.sortedBy { it.attempt }

        private fun failedJobs(jobs: List<AttemptJob>) = jobs.filter { it.conclusion in FAILED }
    }
}
