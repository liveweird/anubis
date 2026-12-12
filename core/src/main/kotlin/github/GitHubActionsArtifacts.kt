package ch.nokillswit.anubis.github

import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant

/**
 * One artifact a workflow run uploaded, as the API lists it: its [sizeBytes] (compressed), the [digest] GitHub computed
 * (`sha256:<hex>`, when it lists one), and the run it came from ([runId] and the [headBranch] that run built, when it names them).
 */
data class WorkflowArtifact(
    val id: Long,
    val name: String,
    val sizeBytes: Long,
    val expired: Boolean,
    val createdAt: Instant,
    val digest: String?,
    val runId: Long?,
    val headBranch: String?,
)

/** One workflow run in full, as far as the artifact lookup needs it: what triggered it ([event]), how it ended, which branch it built. */
data class RunDetails(
    val id: Long,
    val headBranch: String?,
    val headSha: String,
    val event: String,
    val conclusion: String?,
    /** The repository the run's branch lives in (`owner/name`): a pull request from a fork has another one. */
    val headRepository: String?,
)

/**
 * The workflow artifacts of GitHub Actions, the one part of the API that also reaches another host (GitHub's artifact storage).
 * Every call blocks; a refusal or an unreachable host throws [GitHubException]. Apart from [GitHub] so that the one transport that
 * leaves GitHub's API is a small thing to read: [KtorGitHubArtifacts].
 */
interface GitHubActionsArtifacts {
    /**
     * The newest [limit] (1 to 100) artifacts of [repo] called [name], newest first, expired ones included (a caller skips them);
     * one request. Null: no such repository.
     */
    fun artifacts(repo: GitHubRepo, name: String, limit: Int): List<WorkflowArtifact>?

    /** Run [runId] of [repo] in full, or null when there is no such run. */
    fun runDetails(repo: GitHubRepo, runId: Long): RunDetails?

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

    override fun artifacts(repo: GitHubRepo, name: String, limit: Int): List<WorkflowArtifact>? {
        require(limit in 1..MAX_PAGE) { "an artifact listing is 1 to $MAX_PAGE long" }
        require(TAG.matches(name)) { "an artifact name is letters, digits, '.', '_' and '-'" }
        return api.getOrNull("/repos/$repo/actions/artifacts", mapOf("name" to name, "per_page" to limit.toString()))?.let { body ->
            json.decodeFromString(ArtifactsDto.serializer(), body).artifacts.mapNotNull { it.artifact() }
        }
    }

    override fun runDetails(repo: GitHubRepo, runId: Long): RunDetails? =
        api.getOrNull("/repos/$repo/actions/runs/$runId")?.let { json.decodeFromString(RunDetailsDto.serializer(), it).details() }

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
    val digest: String? = null,
    @SerialName("workflow_run") val run: ArtifactRunDto? = null,
) {
    fun artifact(): WorkflowArtifact? =
        createdAt?.let { WorkflowArtifact(id, name, sizeBytes, expired, Instant.parse(it), digest, run?.id, run?.headBranch) }
}

@Serializable
private data class ArtifactRunDto(val id: Long? = null, @SerialName("head_branch") val headBranch: String? = null)

@Serializable
private data class RunDetailsDto(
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
