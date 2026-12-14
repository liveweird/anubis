package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.AttemptJobs
import ch.nokillswit.anubis.github.CompletedRun
import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.Release
import ch.nokillswit.anubis.github.WorkflowRun

/**
 * What GitHub says of the completed runs: each workflow's [listings] (newest first), the jobs of each run's attempts, and the
 * workflow files at a commit (`<path>@<sha>`; a null text is a file that is not there). One constructor parameter of [FakeGitHub],
 * which has no room for more (detekt's `LongParameterList`).
 */
internal class CompletedRuns(
    val listings: Map<String, List<CompletedRun>> = emptyMap(),
    val attempts: Map<Long, AttemptJobs> = emptyMap(),
    val files: Map<String, String?> = emptyMap(),
)

/**
 * GitHub as a map: the budgets file, each workflow's successful runs (in the API's newest-first order), each run's jobs, and the
 * open pull requests (oldest first, as asked for) of every author, and the releases of each repository (`owner/name`) in the API's
 * order: a listing is the first `limit` of them, a release by tag is found among all of them, the completed runs of each workflow
 * (newest first; a listing is the first `limit` of them) and the jobs of each run's attempts. Every question asked is kept in [asked].
 */
internal class FakeGitHub(
    val budgets: String? = null,
    val runs: Map<String, List<WorkflowRun>> = emptyMap(),
    val jobs: Map<Long, List<Job>> = emptyMap(),
    val pulls: List<PullRequest> = emptyList(),
    val releases: Map<String, List<Release>> = emptyMap(),
    val completed: CompletedRuns = CompletedRuns(),
) : GitHub {
    val asked = mutableListOf<String>()

    override fun defaultBranch(repo: GitHubRepo) = "main"

    override fun file(repo: GitHubRepo, path: String, ref: String): String? {
        asked += "file $path@$ref"
        val key = "$path@$ref"
        return if (completed.files.containsKey(key)) completed.files[key] else budgets
    }

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? {
        asked += "runs $workflow@$branch limit $limit"
        return runs[workflow]
    }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = jobs.getValue(runId)

    override fun completedRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<CompletedRun>? {
        asked += "completed $workflow@$branch limit $limit"
        return completed.listings[workflow]?.take(limit)
    }

    override fun attemptJobs(repo: GitHubRepo, runId: Long): AttemptJobs {
        asked += "attempts $runId"
        return completed.attempts.getValue(runId)
    }

    override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> {
        asked += "pulls $repo $author limit $limit"
        return pulls.take(limit)
    }

    override fun releases(repo: GitHubRepo, limit: Int): List<Release>? {
        asked += "releases $repo limit $limit"
        return releases[repo.toString()]?.take(limit)
    }

    override fun release(repo: GitHubRepo, tag: String): Release? {
        asked += "release $repo $tag"
        return releases[repo.toString()]?.firstOrNull { it.tag == tag }
    }
}
