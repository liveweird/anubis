package ch.nokillswit.anubis.github

import java.util.concurrent.ConcurrentHashMap

/**
 * What one question to GitHub answered or failed with, kept for the life of the instance: [of] asks a distinct key once, even
 * when several threads ask at the same time (the others wait for the one request), and every later asker gets the same answer
 * or the same exception again.
 */
private class Memo<T> {
    private val answers = ConcurrentHashMap<List<Any>, Lazy<Result<T>>>()

    fun of(key: List<Any>, ask: () -> T): T = answers.computeIfAbsent(key) {
        // runCatching on purpose: a failure is an answer too, whatever it is. A refused or unreachable question is not asked again.
        lazy { runCatching(ask) }
    }.value.getOrThrow()
}

/**
 * A [GitHub] that asks [delegate] each distinct question once for its whole life, the answer or the failure alike: the checks of
 * one run ask the same things (the default branch, the runs of `ci.yml`, a run's jobs), and a run is one process, so one
 * instance is one run. Safe to call from the runtime's concurrent checks: identical concurrent calls wait for one request.
 */
class MemoGitHub(private val delegate: GitHub) : GitHub {
    private val defaultBranches = Memo<String>()
    private val files = Memo<String?>()
    private val runs = Memo<List<WorkflowRun>?>()
    private val jobs = Memo<List<Job>>()
    private val pulls = Memo<List<PullRequest>>()

    override fun defaultBranch(repo: GitHubRepo): String = defaultBranches.of(listOf(repo)) { delegate.defaultBranch(repo) }

    override fun file(repo: GitHubRepo, path: String, ref: String): String? =
        files.of(listOf(repo, path, ref)) { delegate.file(repo, path, ref) }

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? =
        runs.of(listOf(repo, workflow, branch, limit)) { delegate.successfulRuns(repo, workflow, branch, limit) }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = jobs.of(listOf(repo, runId)) { delegate.jobs(repo, runId) }

    override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> =
        pulls.of(listOf(repo, author, limit)) { delegate.openPullRequests(repo, author, limit) }
}
