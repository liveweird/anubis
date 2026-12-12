package ch.nokillswit.anubis.github

import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPath
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * One artifact a workflow run uploaded, as the API lists it: its [sizeBytes] (compressed), the [digest] GitHub computed
 * (`sha256:<hex>`, when it lists one), and, when it lists them, when it was [createdAt] and when it [expiresAt]. The run it belongs
 * to is the one it was asked of.
 */
data class WorkflowArtifact(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val expired: Boolean,
    val createdAt: Instant,
    val digest: String?,
    val expiresAt: Instant? = null,
)

/** One workflow run, as far as the artifact lookup needs it: what triggered it ([event]), how it ended, which branch it built. */
data class RunDetails(
    val id: Long,
    val headBranch: String?,
    val headSha: String,
    val event: String,
    val conclusion: String?,
    /** The repository the run's branch lives in (`owner/name`): a run of a fork has another one. */
    val headRepository: String?,
)

/**
 * The workflow artifacts of GitHub Actions, the one part of the API that also reaches another host (GitHub's artifact storage).
 * Every call blocks; a refusal or an unreachable host throws [GitHubException]. Apart from [GitHub] so that the one transport that
 * leaves GitHub's API is a small thing to read: [KtorGitHubArtifacts].
 */
interface GitHubActionsArtifacts {
    /**
     * The newest [limit] (1 to 100) runs of [repo] on [branch] that were triggered by a push and succeeded, newest first (GitHub
     * filters; a caller still checks, as a tag may be named like a branch and a fork's branch like the repo's); one request. Null:
     * no such repository.
     */
    fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>?

    /**
     * The artifacts of run [runId] of [repo] called [name], expired ones included (a caller skips them); one request. Null: no
     * such run.
     */
    fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>?

    /**
     * Whether commit [sha] is on [branch] of [repo] (the branch contains it: GitHub's comparison says the commit is `behind` the
     * branch, or `identical` to it); one request. False too when GitHub has no such commit.
     */
    fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean

    /**
     * The bytes of artifact [artifactId] of [repo] (a zip), read whole and at most [maxBytes] of them: a longer one is a
     * [GitHubException]. Two requests (GitHub answers with a redirect to its storage, and only to its storage); never asked twice
     * by a memo, since the bytes are large.
     */
    fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray
}

/**
 * [GitHubActionsArtifacts] over the shared [api] connection (its token, its bounds, its budget). An artifact's zip is the one thing
 * read from another host: GitHub answers the download with a redirect to a read-only signed address of its own storage, and only
 * that address is followed, by [blobClient], a client of its own that is never given the token and follows no redirect
 * ([ArtifactStorage] says which address, and how its secret is kept). Both requests spend the budget.
 */
class KtorGitHubArtifacts internal constructor(private val api: GitHubApi, blobClient: HttpClient) : GitHubActionsArtifacts {
    private val storage = ArtifactStorage(blobClient) { api.spend() }

    override fun pushRuns(repo: GitHubRepo, branch: String, limit: Int): List<RunDetails>? {
        require(limit in 1..MAX_PAGE) { "a run listing is 1 to $MAX_PAGE long" }
        val query = mapOf("branch" to branch, "event" to "push", "status" to "success", "per_page" to limit.toString())
        return api.getOrNull("/repos/$repo/actions/runs", query)?.let { body ->
            json.decodeFromString(PushRunsDto.serializer(), body).runs.map { it.details() }
        }
    }

    override fun runArtifacts(repo: GitHubRepo, runId: Long, name: String): List<WorkflowArtifact>? {
        require(TAG.matches(name)) { "an artifact name is letters, digits, '.', '_' and '-'" }
        return api.getOrNull("/repos/$repo/actions/runs/$runId/artifacts", mapOf("name" to name))?.let { body ->
            json.decodeFromString(ArtifactsDto.serializer(), body).artifacts.mapNotNull { it.artifact() }
        }
    }

    override fun isOnBranch(repo: GitHubRepo, branch: String, sha: String): Boolean {
        // Nothing the API sent is put in a path unchecked: a commit is hexadecimal, and a branch name is encoded.
        val body = if (COMMIT.matches(sha)) {
            api.getOrNull("/repos/$repo/compare/${branch.encodeURLPath()}...$sha", mapOf("per_page" to "1"))
        } else {
            null
        }
        return body != null && json.decodeFromString(ComparisonDto.serializer(), body).status in CONTAINED
    }

    override fun downloadArtifact(repo: GitHubRepo, artifactId: Long, maxBytes: Int): ByteArray {
        val path = "/repos/$repo/actions/artifacts/$artifactId/zip"
        val location = api.send(path) { response ->
            when (response.status) {
                HttpStatusCode.Found -> response.headers[HttpHeaders.Location]
                HttpStatusCode.NotFound, HttpStatusCode.Gone ->
                    throw GitHubException("GitHub has no artifact $artifactId of $repo (it expired, or was deleted)")
                else -> throw GitHubException(api.refusal(path, response))
            }
        }
        return storage.read(location, maxBytes)
    }
}

private val COMMIT = Regex("[0-9a-fA-F]{40,64}")

/** A commit is on the branch when it is the branch's own tip, or behind it (GitHub's comparison says `identical` or `behind`). */
private val CONTAINED = setOf("behind", "identical")

@Serializable
private data class ArtifactsDto(val artifacts: List<ArtifactDto>)

/** An artifact as the API lists it; one without a creation time cannot be aged, so it is not one anybody can use. */
@Serializable
private data class ArtifactDto(
    val id: Long,
    val name: String,
    @SerialName("size_in_bytes") val sizeBytes: Long,
    val expired: Boolean = false,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    val digest: String? = null,
) {
    fun artifact(): WorkflowArtifact? =
        createdAt?.let { WorkflowArtifact(id, name, sizeBytes, expired, Instant.parse(it), digest, expiresAt?.let(Instant::parse)) }
}

@Serializable
private data class PushRunsDto(@SerialName("workflow_runs") val runs: List<PushRunDto>)

@Serializable
private data class PushRunDto(
    val id: Long,
    @SerialName("head_branch") val headBranch: String? = null,
    @SerialName("head_sha") val headSha: String,
    val event: String,
    val conclusion: String? = null,
    @SerialName("head_repository") val headRepository: HeadRepositoryDto? = null,
) {
    fun details() = RunDetails(id, headBranch, headSha, event, conclusion, headRepository?.fullName)
}

@Serializable
private data class HeadRepositoryDto(@SerialName("full_name") val fullName: String? = null)

@Serializable
private data class ComparisonDto(val status: String)
