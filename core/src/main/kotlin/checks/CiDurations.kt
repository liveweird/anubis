package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.Severity
import java.time.Duration
import java.time.Instant
import kotlin.math.roundToLong

/**
 * CI job durations against the repo's own budgets (DESIGN.md M1-4), the logic of the family's `scripts/timings/ci-times.mjs`:
 * for each job of the [workflows] on the default branch, the median duration of its last `trend.window` successful runs,
 * compared with `budgets.ci.<job>.alarm` in `scripts/timings/budgets.json`. Cancelled and failed runs are never counted.
 * Unlike `ci-times.mjs`, which reports each workflow on its own, a job name's samples are pooled across the workflows: a budget
 * row names a job, not a workflow (no sibling has a job that succeeds in two workflows today).
 *
 * Measurements: `budget_declared` (1 or 0), `jobs_over_alarm`, `budgets_unmeasured` (rows no job matched), and per job
 * `<job>_median_s` and, when budgeted, `<job>_alarm_s`, so a raised budget shows in the trend too.
 */
class CiDurations(
    private val github: GitHub,
    private val workflows: List<String> = DEFAULT_WORKFLOWS,
    private val runsPerWorkflow: Int = DEFAULT_RUNS,
) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf("budget_declared", "jobs_over_alarm", "budgets_unmeasured")

    override fun run(context: CheckContext): CheckOutcome {
        val repo = GitHubRepo.of(context.repo.address)
            ?: return CheckOutcome.failed("${context.repo.address} is not a github.com repository")
        return try {
            measure(repo)
        } catch (e: Unmeasurable) {
            CheckOutcome.failed(e.reason, PROVENANCE)
        }
    }

    private fun measure(repo: GitHubRepo): CheckOutcome {
        val branch = github.defaultBranch(repo)
        val budgets = github.file(repo, Budgets.PATH, branch)?.let { text ->
            try {
                Budgets.parse(text)
            } catch (e: InvalidBudgets) {
                throw Unmeasurable(e.reason, e)
            }
        }
        val jobs = samples(repo, branch) ?: throw Unmeasurable("none of ${workflows.joinToString()} exists on $branch")
        return Assessment(budgets).apply { jobs.toSortedMap().forEach(::add) }.outcome()
    }

    /** Each job's durations in seconds, oldest first, with the workflow it ran in; null when none of the workflows exists. */
    private fun samples(repo: GitHubRepo, branch: String): Map<String, JobSamples>? {
        val found = workflows.mapNotNull { workflow ->
            github.successfulRuns(repo, workflow, branch, runsPerWorkflow)?.let { runs -> workflow to runs }
        }
        if (found.isEmpty()) return null
        val rows = found.flatMap { (workflow, runs) ->
            runs.flatMap { run -> github.jobs(repo, run.id).mapNotNull { job -> sample(run.createdAt, workflow, job) } }
        }
        return rows.sortedBy { it.at }.groupBy { it.job }.mapValues { (_, all) -> JobSamples(all.first().workflow, all.map { it.seconds }) }
    }

    private fun sample(at: Instant, workflow: String, job: Job): Sample? {
        val started = job.startedAt
        val completed = job.completedAt
        return if (job.conclusion == "success" && started != null && completed != null) {
            Sample(at, workflow, job.name, Duration.between(started, completed).toMillis() / MILLIS)
        } else {
            null
        }
    }

    /** The measurements and findings of one repo, built job by job. */
    private class Assessment(private val budgets: Budgets?) {
        private val window = budgets?.window ?: Budgets.DEFAULT_WINDOW
        private val measurements = mutableListOf<Measurement>()
        private val findings = mutableListOf<Finding>()
        private val named = mutableMapOf<String, String>()
        private val measuredJobs = mutableSetOf<String>()
        private var overAlarm = 0

        fun add(job: String, samples: JobSamples) {
            measuredJobs += job
            val median = median(samples.seconds.takeLast(window))
            val key = measurementKey(job)
            val clash = named.putIfAbsent(key, job)
            // A clashing name loses only its measurements: the job is still held against its budget.
            val stem = if (clash == null) key else null
            if (stem == null) {
                findings += Finding(samples.path, null, Severity.LOW, "job $job is not recorded: its name reads as $key, like job $clash")
            } else {
                measurements += Measurement("${stem}_median_s", median, SECONDS, Direction.LOWER_IS_BETTER)
            }
            budgets?.let { it.ci[job] }?.let { budget -> compare(job, stem, samples, median, budget) }
        }

        private fun compare(job: String, stem: String?, samples: JobSamples, median: Double, budget: Budget) {
            stem?.let { measurements += Measurement("${it}_alarm_s", budget.alarm, SECONDS, Direction.LOWER_IS_BETTER) }
            val of = "job $job: median ${human(median)} of ${minOf(window, samples.seconds.size)} run(s)"
            if (median > budget.alarm) {
                overAlarm++
                findings += Finding(samples.path, null, Severity.HIGH, "$of is over the alarm ${human(budget.alarm)}")
            } else if (budget.target != null && median > budget.target) {
                findings += Finding(samples.path, null, Severity.LOW, "$of is over the target ${human(budget.target)}")
            }
        }

        fun outcome(): CheckOutcome {
            val unmeasured = budgets?.ci.orEmpty().keys.filter { it !in measuredJobs }
            unmeasured.forEach {
                findings += Finding(Budgets.PATH, null, Severity.LOW, "budget ci.$it: no successful job of that name in the recent runs")
            }
            if (budgets == null) {
                findings += Finding(Budgets.PATH, null, Severity.HIGH, "no budget declared: the repo has no ${Budgets.PATH}")
            }
            measurements += Measurement("budget_declared", if (budgets == null) 0.0 else 1.0, "flag", Direction.HIGHER_IS_BETTER)
            measurements += Measurement("jobs_over_alarm", overAlarm.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            measurements += Measurement("budgets_unmeasured", unmeasured.size.toDouble(), COUNT, Direction.LOWER_IS_BETTER)
            return CheckOutcome(measurements, findings, PROVENANCE)
        }
    }

    /** A job or a budgets file that cannot be measured: an `ERROR`, never a verdict. */
    private class Unmeasurable(val reason: String, cause: Throwable? = null) : Exception(reason, cause)

    private data class Sample(val at: Instant, val workflow: String, val job: String, val seconds: Double)

    private data class JobSamples(val workflow: String, val seconds: List<Double>) {
        val path get() = ".github/workflows/$workflow"
    }

    companion object {
        val ID = CheckId("ci-durations")

        /** The main workflow (`ci.yml`; Lettuce's `quality.yml`) and the nightly `e2e.yml`, as `ci-times.mjs` reads them. */
        private val DEFAULT_WORKFLOWS = listOf("ci.yml", "e2e.yml", "quality.yml")
        private const val DEFAULT_RUNS = 20 // Budgets.MAX_WINDOW
        private val PROVENANCE = Provenance("github-actions-api", KtorGitHub.API_VERSION)
        private const val SECONDS = "s"
        private const val COUNT = "count"
        private const val MILLIS = 1000.0
        private const val MAX_KEY = 52
        private const val MINUTE = 60L
        private const val HOUR = 3600L

        /** A job name as a measurement-name stem: lowercase letters, digits and single underscores. */
        internal fun measurementKey(job: String): String =
            job.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(MAX_KEY).trimEnd('_').ifEmpty { "job" }

        internal fun median(values: List<Double>): Double {
            val sorted = values.sorted()
            val mid = sorted.size / 2
            return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2
        }

        /** `45s`, `3m05s`, `1h02m`: `ci-times.mjs`'s format in whole seconds (it shows tenths below 10 s). */
        internal fun human(seconds: Double): String {
            val s = seconds.roundToLong()
            return when {
                s < MINUTE -> "${s}s"
                s < HOUR -> "${s / MINUTE}m${(s % MINUTE).toString().padStart(2, '0')}s"
                else -> "${s / HOUR}h${(s % HOUR / MINUTE).toString().padStart(2, '0')}m"
            }
        }
    }
}
