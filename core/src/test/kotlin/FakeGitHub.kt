package ch.nokillswit.anubis

import ch.nokillswit.anubis.github.GitHub
import ch.nokillswit.anubis.github.GitHubRepo
import ch.nokillswit.anubis.github.Job
import ch.nokillswit.anubis.github.PullRequest
import ch.nokillswit.anubis.github.WorkflowRun

/**
 * GitHub as a map: the budgets file, each workflow's successful runs (in the API's newest-first order), each run's jobs, and the
 * open pull requests (oldest first, as asked for) of every author. Every question asked is kept in [asked].
 */
internal class FakeGitHub(
    val budgets: String? = null,
    val runs: Map<String, List<WorkflowRun>> = emptyMap(),
    val jobs: Map<Long, List<Job>> = emptyMap(),
    val pulls: List<PullRequest> = emptyList(),
) : GitHub {
    val asked = mutableListOf<String>()

    override fun defaultBranch(repo: GitHubRepo) = "main"

    override fun file(repo: GitHubRepo, path: String, ref: String): String? {
        asked += "file $path@$ref"
        return budgets
    }

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? {
        asked += "runs $workflow@$branch limit $limit"
        return runs[workflow]
    }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = jobs.getValue(runId)

    override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> {
        asked += "pulls $repo $author limit $limit"
        return pulls.take(limit)
    }
}
