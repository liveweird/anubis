package ch.nokillswit.anubis.github

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.time.Instant

/** A repository on github.com, as the API names it (`owner/name`). */
data class GitHubRepo(val owner: String, val name: String) {
    override fun toString(): String = "$owner/$name"

    companion object {
        private val ADDRESS = Regex("^https://github\\.com/([A-Za-z0-9-]{1,39})/([A-Za-z0-9._-]{1,100})$")

        /** The repo at a canonical repo address (`RepoRef.address`), or null when it is not a github.com repository. */
        fun of(address: String): GitHubRepo? = ADDRESS.matchEntire(address)?.let { GitHubRepo(it.groupValues[1], it.groupValues[2]) }
    }
}

/** One workflow run, as far as the checks need it. */
data class WorkflowRun(val id: Long, val createdAt: Instant)

/** One job of a run; the times are null for a job that never started or never finished. */
data class Job(val name: String, val conclusion: String?, val startedAt: Instant?, val completedAt: Instant?)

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
}

/** GitHub refused a call or could not be reached; the message never carries the token. */
class GitHubException(message: String) : RuntimeException(message)

/** The read-only GitHub token, kept in a file only its owner reads (DESIGN.md §12, "GitHub token"). */
object GitHubToken {
    private val GROUP_OR_OTHERS = setOf(
        PosixFilePermission.GROUP_READ, PosixFilePermission.GROUP_WRITE, PosixFilePermission.GROUP_EXECUTE,
        PosixFilePermission.OTHERS_READ, PosixFilePermission.OTHERS_WRITE, PosixFilePermission.OTHERS_EXECUTE,
    )

    /**
     * The token in [file], or null when there is no such file (the API is then called anonymously, at 60 requests an hour).
     * A file that others may read, cannot be read, or does not hold one printable token is refused with an
     * [IllegalArgumentException] whose message never carries the file's content.
     */
    fun read(file: Path): String? {
        if (!Files.exists(file)) return null
        val content = try {
            require(Files.getPosixFilePermissions(file).none { it in GROUP_OR_OTHERS }) {
                "the GitHub token file $file may be read by others: chmod 600 it"
            }
            Files.readString(file)
        } catch (e: IOException) {
            throw IllegalArgumentException("the GitHub token file $file cannot be read (${e.javaClass.simpleName})", e)
        }
        val token = content.trim()
        // Printable ASCII only: a control character would end up in an HTTP library's error message, the token with it.
        require(token.isNotEmpty() && token.all { it in '!'..'~' }) { "the GitHub token file $file does not hold one token" }
        return token
    }
}
