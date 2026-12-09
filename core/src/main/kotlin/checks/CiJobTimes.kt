package ch.nokillswit.anubis.checks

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
import ch.nokillswit.anubis.model.ReadsRepo
import ch.nokillswit.anubis.model.RepoTree
import ch.nokillswit.anubis.model.Severity
import java.util.Locale

/**
 * CI job durations against the repo's own alarms and against the jobs' time-outs (DESIGN.md M2-4). The window: each of the
 * [workflows] on the default branch gives its newest [runsPerWorkflow] successful runs ([CiSamples]); a job's samples are pooled
 * per job NAME across the workflows (a name two workflows share pools both) and cut to the newest [runsPerWorkflow] samples.
 * For each job, the median and the p90 (nearest rank) of that window. The repo's budgets (`scripts/timings/budgets.json`) and
 * workflows (`.github/workflows/<name>`) are read from the repo's snapshot, never from the API, so a measurement is a function
 * of the snapshot's commit and the API's answers; nothing a repo holds is run. A job is held against `budgets.ci.<job>` by the
 * name the API gives it, and against the `timeout-minutes` of the job that name belongs to ([WorkflowJobs]; every leg of a
 * matrix job has the job's own).
 *
 * Measurements: `budget_declared` (1 or 0), `jobs_p90_over_alarm`, `jobs_over_target` (p90 over the budget's target, alarm or
 * not), `jobs_without_timeout` (declarations with none that a run named: GitHub's 360 minutes apply, and count in
 * `timeout_use_pct`; a declaration counts once, however many legs its matrix has), `jobs_timeout_unknown` (the jobs DECLARED in
 * the sampled workflows, those a sampled job ran in, whose `timeout-minutes` is there but unusable: an expression, not a
 * positive number, a merge key, a reusable workflow that is not followed; a declaration counts once, a run named it or not; a
 * job the API names that no workflow declares is not counted, it has its own finding), `timeout_use_pct` (the highest p90 as a
 * share of its job's time-out, 0 when none is known), `budgets_unmeasured` (rows no job matched), and per job `<job>_median_s`,
 * `<job>_p90_s`, and when budgeted `<job>_alarm_s` and when known `<job>_timeout_s`. A job whose time-out is not known (an
 * expression, or not declared in the workflow file) is left out of `timeout_use_pct` and says so in a finding; so does a
 * declared job with an unusable time-out that no run named. A repo without a budgets file is measured, with `budget_declared` 0.
 */
class CiJobTimes(
    private val github: GitHub,
    private val workflows: List<String> = CiSamples.DEFAULT_WORKFLOWS,
    private val runsPerWorkflow: Int = CiSamples.DEFAULT_RUNS,
) : Check, ReadsRepo {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf(
        "budget_declared",
        "jobs_p90_over_alarm",
        "timeout_use_pct",
        "jobs_over_target",
        "jobs_without_timeout",
        "jobs_timeout_unknown",
        "budgets_unmeasured",
    )

    override fun run(context: CheckContext): CheckOutcome {
        val repo = GitHubRepo.of(context.repo.address)
            ?: return CheckOutcome.failed("${context.repo.address} is not a github.com repository")
        return try {
            measure(repo, context.source.tree)
        } catch (e: Unmeasurable) {
            CheckOutcome.failed(e.reason, CiSamples.PROVENANCE)
        }
    }

    private fun measure(repo: GitHubRepo, tree: RepoTree): CheckOutcome {
        val budgets = unmeasurable { optional(tree, Budgets.PATH)?.let(Budgets::parse) }
        val declared = unmeasurable { workflows.associateWith { workflow -> workflowJobs(tree, workflow) } }
        val branch = github.defaultBranch(repo)
        val jobs = CiSamples.collect(github, repo, branch, workflows, runsPerWorkflow)
            ?: throw Unmeasurable("none of ${workflows.joinToString()} exists on $branch")
        if (jobs.isEmpty()) throw Unmeasurable("no successful run of ${workflows.joinToString()} on $branch")
        return Assessment(budgets, declared, runsPerWorkflow).apply { jobs.toSortedMap().forEach(::add) }.outcome()
    }

    private fun workflowJobs(tree: RepoTree, workflow: String): WorkflowJobs? {
        val path = "$WORKFLOWS/$workflow"
        val read = { file: String -> optional(tree, file, ManifestFiles.MAX_WORKFLOW_BYTES) }
        return read(path)?.let { text -> WorkflowJobs.parse(path, text, read) }
    }

    /** The text of the repo file at [path], or null when the repo has none; [UnreadableManifest] over [maxBytes]. */
    private fun optional(tree: RepoTree, path: String, maxBytes: Int = ManifestFiles.MAX_BYTES): String? =
        if (tree.files.any { it.path == path }) ManifestFiles.read(tree, path, maxBytes) else null

    /** [read] with the ways a repo's own files can be unreadable turned into an `ERROR`. */
    private fun <T> unmeasurable(read: () -> T): T = try {
        read()
    } catch (e: InvalidBudgets) {
        throw Unmeasurable(e.reason, e)
    } catch (e: InvalidWorkflow) {
        throw Unmeasurable(e.reason, e)
    } catch (e: UnreadableManifest) {
        throw Unmeasurable(e.reason, e)
    }

    /** The measurements and findings of one repo, built job by job. */
    private class Assessment(private val budgets: Budgets?, private val declared: Map<String, WorkflowJobs?>, private val runs: Int) {
        private val measurements = mutableListOf<Measurement>()
        private val findings = mutableListOf<Finding>()
        private val named = mutableMapOf<String, String>()
        private val measuredJobs = mutableSetOf<String>()
        private var overAlarm = 0
        private var overTarget = 0
        private val withoutTimeout = mutableSetOf<WorkflowJob>()
        private val unknownSeen = mutableSetOf<WorkflowJob>()
        private val sampledWorkflows = mutableSetOf<String>()
        private var highestUse = 0.0

        fun add(job: String, samples: JobSamples) {
            measuredJobs += job
            sampledWorkflows += samples.workflow
            val recent = samples.seconds.takeLast(runs)
            val p90 = percentile90(recent)
            val timeout = timeout(job, samples)
            val key = CiDurations.measurementKey(job)
            val clash = named.putIfAbsent(key, job)
            if (clash == null) {
                measurements += Measurement("${key}_median_s", CiDurations.median(recent), SECONDS, Direction.LOWER_IS_BETTER)
                measurements += Measurement("${key}_p90_s", p90, SECONDS, Direction.LOWER_IS_BETTER)
                timeout?.let { measurements += Measurement("${key}_timeout_s", it, SECONDS, Direction.LOWER_IS_BETTER) }
            } else {
                findings += Finding(samples.path, null, Severity.LOW, "job $job is not recorded: its name reads as $key, like job $clash")
            }
            val of = "job $job: p90 ${human(p90)} of ${recent.size} run(s)"
            timeout?.let { limit -> useOf(of, p90, limit, samples.path) }
            budgets?.ci.orEmpty()[job]?.let { budget -> compare(of, p90, budget, samples.path, key.takeIf { clash == null }) }
        }

        /** The job's time-out in seconds (GitHub's default when it declares none), or null when it is not known. */
        private fun timeout(job: String, samples: JobSamples): Double? {
            val declaration = declared[samples.workflow]?.find(job)
            if (declaration == null) {
                val message = "job $job: it is not declared in ${samples.path}, so its time-out is not known"
                findings += Finding(samples.path, null, Severity.LOW, message)
                return null
            }
            val at = declaration.path
            val line = declaration.line
            return when (val limit = declaration.timeout) {
                is TimeOut.Minutes -> limit.value * MINUTE
                is TimeOut.Unknown -> {
                    unknownSeen += declaration
                    findings += Finding(at, line, Severity.LOW, "job $job: ${limit.reason}, so its time-out is not known")
                    null
                }
                is TimeOut.Missing -> {
                    withoutTimeout += declaration
                    val message = "job $job has no timeout-minutes: GitHub's ${WorkflowJobs.DEFAULT_MINUTES.toInt()} minutes apply"
                    findings += Finding(at, line, Severity.LOW, message)
                    WorkflowJobs.DEFAULT_MINUTES * MINUTE
                }
            }
        }

        private fun useOf(of: String, p90: Double, timeout: Double, path: String) {
            val use = p90 / timeout * PERCENT
            highestUse = maxOf(highestUse, use)
            if (use > HEADROOM_PCT) {
                val used = "$of is ${String.format(Locale.ROOT, "%.1f", use)}% of its time-out ${human(timeout)}"
                val message = "$used, over the ${HEADROOM_PCT.toInt()}% headroom"
                findings += Finding(path, null, Severity.MEDIUM, message)
            }
        }

        private fun compare(of: String, p90: Double, budget: Budget, path: String, stem: String?) {
            stem?.let { measurements += Measurement("${it}_alarm_s", budget.alarm, SECONDS, Direction.LOWER_IS_BETTER) }
            val overTheAlarm = p90 > budget.alarm
            if (overTheAlarm) {
                overAlarm++
                findings += Finding(path, null, Severity.HIGH, "$of is over the alarm ${human(budget.alarm)}")
            }
            if (budget.target != null && p90 > budget.target) {
                overTarget++
                if (!overTheAlarm) {
                    findings += Finding(path, null, Severity.LOW, "$of is over the target ${human(budget.target)}")
                }
            }
        }

        /** The declared jobs of the sampled workflows whose time-out is unusable: their count, a finding for those no run named. */
        private fun unusableTimeouts(): Int {
            val unusable = declared.filterKeys { it in sampledWorkflows }.values.filterNotNull().flatMap { workflow ->
                workflow.jobs.mapNotNull { job -> (job.timeout as? TimeOut.Unknown)?.let { job to it.reason } }
            }
            unusable.filter { (job, _) -> job !in unknownSeen }.forEach { (job, reason) ->
                findings += Finding(job.path, job.line, Severity.LOW, "job ${job.name}: $reason, so its time-out is not known")
            }
            return unusable.size
        }

        fun outcome(): CheckOutcome {
            val unknown = unusableTimeouts()
            val unmeasured = budgets?.ci.orEmpty().keys.filter { it !in measuredJobs }
            unmeasured.forEach {
                findings += Finding(
                    Budgets.PATH,
                    null,
                    Severity.LOW,
                    "budget ci.$it: no successful job of that name in the recent runs (a span inside a job is not measured)",
                )
            }
            if (budgets == null) {
                findings += Finding(Budgets.PATH, null, Severity.HIGH, "no budget declared: the repo has no ${Budgets.PATH}")
            }
            measurements += Measurement("budget_declared", if (budgets == null) 0.0 else 1.0, "flag", Direction.HIGHER_IS_BETTER)
            measurements += Measurement("jobs_p90_over_alarm", overAlarm.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            measurements += Measurement("timeout_use_pct", highestUse, "pct", Direction.LOWER_IS_BETTER)
            measurements += Measurement("jobs_over_target", overTarget.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            measurements += Measurement("jobs_without_timeout", withoutTimeout.size.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            measurements += Measurement("jobs_timeout_unknown", unknown.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            measurements += Measurement("budgets_unmeasured", unmeasured.size.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            return CheckOutcome(measurements, findings, CiSamples.PROVENANCE)
        }
    }

    /** A repo whose files cannot be read as budgets or workflows, or whose runs say nothing: an `ERROR`, never a verdict. */
    private class Unmeasurable(val reason: String, cause: Throwable? = null) : Exception(reason, cause)

    companion object {
        val ID = CheckId("ci-job-times")

        /** A job's p90 is held to this share of its time-out (the pack's bar, `timeout_use_pct`): the headroom against a slow day. */
        const val HEADROOM_PCT = 50.0

        private const val WORKFLOWS = ".github/workflows"
        private const val SECONDS = "s"
        private const val COUNT = "count"
        private const val PERCENT = 100.0
        private const val MINUTE = 60.0
        private const val NINE = 9
        private const val TEN = 10

        /** The nearest-rank 90th percentile: the value at rank `ceil(0.9 n)` of the sorted values, in integers so it never drifts. */
        internal fun percentile90(values: List<Double>): Double = values.sorted()[(NINE * values.size + NINE) / TEN - 1]
    }
}

private fun human(seconds: Double) = CiDurations.human(seconds)
