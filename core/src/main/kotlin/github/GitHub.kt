package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.secrets.SecretFile
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

/** A repository on github.com, as the API names it (`owner/name`). */
data class GitHubRepo(val owner: String, val name: String) {
    override fun toString(): String = "$owner/$name"

    companion object {
        // The name is never `.` or `..`: it enters an API path that carries the token, and a dot segment would climb out of it.
        private val ADDRESS = Regex("^https://github\\.com/([A-Za-z0-9-]{1,39})/((?!\\.{1,2}$)[A-Za-z0-9._-]{1,100})$")

        /**
         * The repo at a canonical repo address (`RepoRef.address`), or null when it is not a github.com repository. The one way to
         * build a repo from text a repo holds: a name with anything but letters, digits, `.`, `_` and `-` (`%2e%2e`, `%2F`, `#`), or
         * that is `.` or `..`, is null.
         */
        fun of(address: String): GitHubRepo? = ADDRESS.matchEntire(address)?.let { GitHubRepo(it.groupValues[1], it.groupValues[2]) }
    }
}

/** One workflow run, as far as the checks need it. */
data class WorkflowRun(val id: Long, val createdAt: Instant)

/** One job of a run; the times are null for a job that never started or never finished. */
data class Job(val name: String, val conclusion: String?, val startedAt: Instant?, val completedAt: Instant?)

/**
 * One completed workflow run, as far as the flake rate needs it: when the run was created (its first attempt; a re-run does not
 * move it), how its latest [attempt] ended ([conclusion]: `success`, `failure`, `cancelled`, `skipped`, `timed_out`, …), the commit
 * it built and what triggered it.
 */
data class CompletedRun(
    val id: Long,
    val createdAt: Instant,
    val conclusion: String?,
    val attempt: Int,
    val headSha: String,
    val headBranch: String?,
    val event: String,
)

/**
 * One job of one [attempt] of a run: how it ended, when a step of it failed the name of the first step that did, how long it [ran]
 * (from its start to its end; null for a job that never started, never finished or had no step that started) and, when the job was
 * stopped while a step ran, that step's name ([cancelledStep]: a cancellation or the job's time-out).
 */
data class AttemptJob(
    val attempt: Int,
    val name: String,
    val conclusion: String?,
    val failedStep: String?,
    val ran: Duration? = null,
    val cancelledStep: String? = null,
)

/** The jobs of every attempt of a run that one page lists; [total] is how many GitHub has (more than [jobs] when the page is full). */
data class AttemptJobs(val total: Int, val jobs: List<AttemptJob>)

/** One open pull request, as far as the checks need it. */
data class PullRequest(val number: Int, val title: String, val createdAt: Instant)

/** One published release of a repository: its git [tag], whether GitHub marks it a [prerelease], and when it was [publishedAt]. */
data class Release(val tag: String, val prerelease: Boolean, val publishedAt: Instant)

/**
 * The read-only slice of the GitHub REST API the checks use. Every call blocks; a refusal or an unreachable API throws
 * [GitHubException], which the check runtime turns into an `ERROR`.
 */
interface GitHub {
    /** The repository's default branch, for example `master`. */
    fun defaultBranch(repo: GitHubRepo): String

    /** The text of the file at [path] on [ref], or null when there is no such file. */
    fun file(repo: GitHubRepo, path: String, ref: String): String?

    /** The newest [limit] successful runs of [workflow] (a file name such as `ci.yml`) on [branch]; null: no such workflow. */
    fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>?

    /** The jobs of run [runId] (its latest attempt). */
    fun jobs(repo: GitHubRepo, runId: Long): List<Job>

    /**
     * The newest [limit] (1 to 100) completed runs of [workflow] (a file name such as `ci.yml`) whose branch is named [branch],
     * newest first, whatever they ended in and whatever triggered them: a caller filters (a pull request from a fork's branch of
     * that name is listed too). One request; null: no such workflow.
     */
    fun completedRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<CompletedRun>?

    /** The jobs of every attempt of run [runId], as far as one page of 100 lists them. One request. */
    fun attemptJobs(repo: GitHubRepo, runId: Long): AttemptJobs

    /**
     * The oldest [limit] (1 to 100) open pull requests of [repo] opened by [author] (a login such as `dependabot[bot]`), oldest
     * first. One request; a repo with more has only the oldest [limit] listed.
     */
    fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest>

    /**
     * The newest [limit] (1 to 100) published releases of [repo], in GitHub's order (a later backport of an old line may sit above
     * a newer line: callers order by version); drafts are left out. One request; null: no such repository.
     */
    fun releases(repo: GitHubRepo, limit: Int): List<Release>?

    /**
     * The published release of [repo] tagged [tag] (one path segment of letters, digits, `.`, `_` and `-`, not `.` or `..`), or
     * null when there is none (no such tag, no such repository, or a tag that is no release).
     */
    fun release(repo: GitHubRepo, tag: String): Release?
}

/** GitHub refused a call or could not be reached; the message never carries the token. */
class GitHubException(override val message: String) : RuntimeException(message)

/** The read-only GitHub token, kept in a file only its owner reads (DESIGN.md §12, "GitHub token"). */
object GitHubToken {
    /** The token in [file], or null when there is no such file (the API is then called anonymously, at 60 requests an hour). */
    fun read(file: Path): String? = SecretFile.read(file, "GitHub token")
}
