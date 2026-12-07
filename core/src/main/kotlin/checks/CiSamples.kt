package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.KtorGitHub
import ch.nokillswit.anubis.model.Provenance
import java.time.Duration
import java.time.Instant

/** One successful job of one run: when the run was created, the [workflow] file it ran in, the [job] name the API gives, its duration. */
internal data class Sample(val at: Instant, val runId: Long, val workflow: String, val job: String, val seconds: Double)

/** A job's durations in seconds, oldest first, with the workflow it first ran in. */
internal data class JobSamples(val workflow: String, val seconds: List<Double>) {
    val path get() = ".github/workflows/$workflow"
}

/**
 * The CI job durations both build-time checks read (`ci-durations`, `ci-job-times`): per job name, its successful runs on the
 * default branch, as `ci-times.mjs` takes them. Only the latest attempt of a run, only jobs that succeeded, and only the time
 * between the job's start and its end, so the time spent queued is never counted.
 */
internal object CiSamples {
    /** The main workflow (`ci.yml`; Lettuce's `quality.yml`) and the nightly `e2e.yml`, as `ci-times.mjs` reads them. */
    val DEFAULT_WORKFLOWS = listOf("ci.yml", "e2e.yml", "quality.yml")

    /** The newest successful runs of each workflow looked at: the most a trend window can ask for ([Budgets] caps it at this). */
    const val DEFAULT_RUNS = 20

    val PROVENANCE = Provenance("github-actions-api", KtorGitHub.API_VERSION)

    private const val MILLIS = 1000.0

    /**
     * Each job's durations in seconds, oldest first (a run's creation time, then its id), with the workflow it ran in; null when
     * none of the [workflows] exists.
     */
    fun collect(github: GitHub, repo: GitHubRepo, branch: String, workflows: List<String>, runsPerWorkflow: Int): Map<String, JobSamples>? {
        val found = workflows.mapNotNull { workflow ->
            github.successfulRuns(repo, workflow, branch, runsPerWorkflow)?.let { runs -> workflow to runs }
        }
        if (found.isEmpty()) return null
        val rows = found.flatMap { (workflow, runs) ->
            runs.flatMap { run -> github.jobs(repo, run.id).mapNotNull { job -> sample(run.createdAt, run.id, workflow, job) } }
        }
        return rows.sortedWith(compareBy<Sample> { it.at }.thenBy { it.runId }).groupBy { it.job }
            .mapValues { (_, all) -> JobSamples(all.first().workflow, all.map { it.seconds }) }
    }

    private fun sample(at: Instant, runId: Long, workflow: String, job: Job): Sample? {
        val started = job.startedAt
        val completed = job.completedAt
        return if (job.conclusion == "success" && started != null && completed != null) {
            Sample(at, runId, workflow, job.name, Duration.between(started, completed).toMillis() / MILLIS)
        } else {
            null
        }
    }
}
