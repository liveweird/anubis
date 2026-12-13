package ch.nokillswit.anubis.github

import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * What one question to GitHub answered or failed with, kept for the life of the instance: [of] asks a distinct key once, even
 * when several threads ask at the same time (the others wait for the one request), and every later asker gets the same answer
 * or the same exception again. The exception is not: an interruption or a cancellation (a check that timed out is cancelled, and
 * its thread interrupted inside the request) says nothing about GitHub, so it is not kept and the next asker asks again.
 */
private class Memo<T> {
    private val answers = ConcurrentHashMap<List<Any>, Lazy<Result<T>>>()

    fun of(key: List<Any>, ask: () -> T): T = answers.computeIfAbsent(key) {
        // A lazy whose initialiser throws stays uninitialised, so the next asker runs ask again.
        lazy {
            // runCatching on purpose: a failure is an answer too, whatever it is. A refused or unreachable question is not asked again.
            val result = runCatching(ask)
            val failure = result.exceptionOrNull()
            if (failure is InterruptedException || failure is InterruptedIOException) Thread.currentThread().interrupt()
            if (failure is InterruptedException || failure is InterruptedIOException || failure is CancellationException) throw failure
            result
        }
    }.value.getOrThrow()
}

/** GitHub names a repository without regard to case (`Actions/Checkout` is `actions/checkout`): one key for both. */
private val GitHubRepo.key: String get() = toString().lowercase()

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
    private val completed = Memo<List<CompletedRun>?>()
    private val attempts = Memo<AttemptJobs>()
    private val releaseLists = Memo<List<Release>?>()
    private val releasesByTag = Memo<Release?>()

    override fun defaultBranch(repo: GitHubRepo): String = defaultBranches.of(listOf(repo.key)) { delegate.defaultBranch(repo) }

    override fun file(repo: GitHubRepo, path: String, ref: String): String? =
        files.of(listOf(repo.key, path, ref)) { delegate.file(repo, path, ref) }

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? =
        runs.of(listOf(repo.key, workflow, branch, limit)) { delegate.successfulRuns(repo, workflow, branch, limit) }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> = jobs.of(listOf(repo.key, runId)) { delegate.jobs(repo, runId) }

    override fun completedRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<CompletedRun>? =
        completed.of(listOf(repo.key, workflow, branch, limit)) { delegate.completedRuns(repo, workflow, branch, limit) }

    override fun attemptJobs(repo: GitHubRepo, runId: Long): AttemptJobs =
        attempts.of(listOf(repo.key, runId)) { delegate.attemptJobs(repo, runId) }

    override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> =
        pulls.of(listOf(repo.key, author, limit)) { delegate.openPullRequests(repo, author, limit) }

    override fun releases(repo: GitHubRepo, limit: Int): List<Release>? =
        releaseLists.of(listOf(repo.key, limit)) { delegate.releases(repo, limit) }

    override fun release(repo: GitHubRepo, tag: String): Release? = releasesByTag.of(listOf(repo.key, tag)) { delegate.release(repo, tag) }
}

/**
 * A [GitHubActionsArtifacts] that asks [delegate] each distinct listing, each distinct run's artifacts and each distinct comparison
 * once for its whole life, as [MemoGitHub] does ([Memo]'s rules). A download is not kept here: an artifact is megabytes. What a run
 * reads from one is kept by `CiReports` (a few numbers), which asks for each artifact once.
 */
class MemoGitHubArtifacts(private val delegate: GitHubActionsArtifacts) : GitHubActionsArtifacts {
    private val pushRuns = Memo<List<RunDetails>?>()
    private val runArtifacts = Memo<List<WorkflowArtifact>?>()
    private val onBranch = Memo<Boolean>()

    override fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>? =
        pushRuns.of(listOf(repo.key, branch, limit)) { delegate.pushRuns(repo, branch, limit) }

    override fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>? =
        runArtifacts.of(listOf(repo.key, runId, name)) { delegate.runArtifacts(repo, runId, name) }

    override fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean =
        onBranch.of(listOf(repo.key, branch, sha)) { delegate.isOnBranch(repo, branch, sha) }

    override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray =
        delegate.downloadArtifact(repo, artifactId, maxBytes)
}
