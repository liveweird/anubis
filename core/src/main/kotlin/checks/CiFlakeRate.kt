package ch.nokillswit.anubis.checks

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
import java.time.Clock
import java.time.Duration
import java.time.Instant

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
 */
class CiFlakeRate(private val github: GitHub, private val clock: Clock) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures =
        setOf("flake_pct", "flaky_runs", "passed_on_rerun", "passed_on_later_run", "failed_runs", "runs_considered")

    override fun run(context: CheckContext): CheckOutcome {
        val repo = GitHubRepo.of(context.repo.address)
            ?: return CheckOutcome.failed("${context.repo.address} is not a github.com repository")
        val branch = github.defaultBranch(repo)
        val since = clock.instant().minus(Duration.ofDays(WINDOW_DAYS))
        val windows = WORKFLOWS.mapNotNull { workflow ->
            github.completedRuns(repo, workflow, branch, RUNS_PER_WORKFLOW)?.let { Window.of(workflow, it, branch, since) }
        }
        val reruns = windows.sumOf { it.reruns.size }
        return when {
            windows.isEmpty() -> failed("none of ${WORKFLOWS.joinToString()} exists on $branch")
            reruns > MAX_LOOKUPS -> failed(
                "$reruns runs on $branch passed on a re-run in the last $WINDOW_DAYS days, over the $MAX_LOOKUPS the check looks into",
            )
            else -> Tally(branch).apply {
                windows.forEach { window -> add(window, window.reruns.associateWith { github.attemptJobs(repo, it.id) }) }
            }.outcome()
        }
    }

    private fun failed(reason: String) = CheckOutcome.failed(reason, CiSamples.PROVENANCE)

    /** The counted runs of one workflow, oldest first, and whether its listing was [cut] short of the window. */
    private class Window(val workflow: String, val runs: List<CompletedRun>, val cut: Boolean) {
        val path get() = "$DIRECTORY/$workflow"

        /** The runs that ended well on a later attempt: each costs one look at its attempts. */
        val reruns get() = runs.filter { it.conclusion == SUCCESS && it.attempt > 1 }

        companion object {
            fun of(workflow: String, listed: List<CompletedRun>, branch: String, since: Instant): Window {
                val own = listed.filter { it.headBranch == branch && it.event in EVENTS && !it.createdAt.isBefore(since) }
                val counted = own.filter { it.conclusion == SUCCESS || it.conclusion in FAILED }
                // A full page whose oldest run is still inside the window: the window's older runs were not listed.
                val cut = listed.size >= RUNS_PER_WORKFLOW && listed.none { it.createdAt.isBefore(since) }
                return Window(workflow, counted.sortedWith(ORDER), cut)
            }
        }
    }

    /** One repo's count, built window by window. */
    private class Tally(private val branch: String) {
        private val flaky = mutableListOf<Pair<CompletedRun, Finding>>()
        private val notes = mutableListOf<Finding>()
        private val workflows = mutableListOf<String>()
        private var counted = 0
        private var failedRuns = 0
        private var onRerun = 0

        fun add(window: Window, attempts: Map<CompletedRun, AttemptJobs>) {
            workflows += window.workflow
            counted += window.runs.size
            failedRuns += window.runs.count { it.conclusion in FAILED }
            window.runs.forEach { run ->
                val jobs = attempts[run]
                if (jobs != null) rerun(window, run, jobs) else later(window, run)
            }
            if (window.cut) {
                val message = "the newest $RUNS_PER_WORKFLOW completed runs do not reach back $WINDOW_DAYS days; " +
                    "the runs before them are not counted"
                notes += Finding(window.path, null, Severity.LOW, message)
            }
        }

        private fun rerun(window: Window, run: CompletedRun, attempts: AttemptJobs) {
            val broke = attempts.jobs.filter { it.attempt < run.attempt && it.conclusion in FAILED }.sortedBy { it.attempt }
            val read = attempts.jobs.size
            if (broke.isNotEmpty()) {
                onRerun++
                val named = broke.map { job -> if (job.failedStep == null) job.name else "${job.name} (${job.failedStep})" }
                val jobs = named.distinct().joinToString()
                val message = "run ${run.id} (${commit(run)}) passed on attempt ${run.attempt}; failed before: $jobs"
                flaky += run to Finding(window.path, null, Severity.MEDIUM, message)
            } else if (attempts.total > read) {
                val message = "run ${run.id}: $read of the ${attempts.total} jobs of its attempts were read and none of them failed; " +
                    "it is not counted as flaky"
                notes += Finding(window.path, null, Severity.LOW, message)
            }
        }

        private fun later(window: Window, run: CompletedRun) {
            val pass = window.runs.takeIf { run.conclusion in FAILED }
                ?.firstOrNull { it.headSha == run.headSha && it.conclusion == SUCCESS && ORDER.compare(it, run) > 0 }
            if (pass != null) {
                val message = "run ${run.id} (${commit(run)}) failed; run ${pass.id} passed later on the same commit"
                flaky += run to Finding(window.path, null, Severity.MEDIUM, message)
            }
        }

        fun outcome(): CheckOutcome {
            val measured = counted >= MIN_RUNS
            val rate = if (measured) listOf(lower("flake_pct", flaky.size * PERCENT / counted, "pct")) else emptyList()
            val tooFew = if (measured) {
                emptyList()
            } else {
                val message = "$counted run(s) of ${workflows.joinToString()} on $branch in the last $WINDOW_DAYS days " +
                    "ended in success or failure; a rate needs $MIN_RUNS: flake_pct is not measured"
                listOf(Finding(DIRECTORY, null, Severity.LOW, message))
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
            return CheckOutcome(rate + counts, tooFew + newestFirst + notes, CiSamples.PROVENANCE)
        }

        private fun lower(name: String, value: Double, unit: String = COUNT) = Measurement(name, value, unit, Direction.LOWER_IS_BETTER)

        private fun commit(run: CompletedRun) = run.headSha.take(SHA_SHOWN)
    }

    companion object {
        val ID = CheckId("flake-rate")

        /** A run counts when it was created in the last so many days. */
        const val WINDOW_DAYS = 30L

        /** The most completed runs one request lists for a workflow (GitHub's page): a busier workflow is counted by its newest. */
        const val RUNS_PER_WORKFLOW = 100

        /** One flaky run in twenty is 5%: over fewer runs a single flake decides the rate, so it is not measured. */
        const val MIN_RUNS = 20

        /** The most runs whose attempts are looked into, one request each (the family's busiest repo had 10 in 30 days). */
        const val MAX_LOOKUPS = 40

        private val WORKFLOWS = CiSamples.DEFAULT_WORKFLOWS
        private val EVENTS = setOf("push", "schedule", "workflow_dispatch")
        private val FAILED = setOf("failure", "timed_out")
        private const val SUCCESS = "success"
        private const val DIRECTORY = ".github/workflows"
        private const val COUNT = "count"
        private const val PERCENT = 100.0
        private const val SHA_SHOWN = 7
        private val ORDER = compareBy<CompletedRun>({ it.createdAt }, { it.id })
    }
}
