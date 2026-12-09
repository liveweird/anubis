package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.http.boundedText
import ch.nokillswit.anubis.http.describeBound
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/** A page of 100 jobs is a few hundred KB, a raw file a budgets file or a workflow: 16 MiB bounds any answer, counted after decoding. */
private const val MAX_ANSWER_BYTES = 16 * 1024 * 1024

/**
 * The most requests one client sends to GitHub in its life, every call counted (a release by tag too). What a normal run asks, from
 * the checks' code paths: per repo, the build-time checks ask the default branch (1), the budgets file (1), the runs of up to
 * three workflows (3, or 6 when the two checks' windows differ) and the jobs of each of their newest 20 runs (at most 60), and
 * the Dependabot check one list (1): about 75. `deps.v2` adds the Gradle releases (one list, shared by every repo through the
 * run's memo) and one list per distinct action repository (shared too: about 15 for the family), plus one request per exact
 * version outside the newest hundred releases (none today). Eight repos in one run are about 650 requests. 3,000 is more than four
 * times that and below the 5,000 an hour a token may send, so a run that spends it ends with this error, not with GitHub's rate
 * limit. The check that meets it is an `ERROR`.
 */
const val MAX_REQUESTS = 3_000

/**
 * [GitHub] over its REST API with Ktor. Sends the token as `Authorization: Bearer`, when there is one, and only to [baseUrl]
 * (outside tests, always [API], through [connect]): the client follows no redirect, so the token cannot be carried to another
 * host. An answer is read as far as the bound of [maxAnswerBytes] decoded bytes (16 MiB outside tests); a longer one is a
 * [GitHubException]. A client sends at most [maxRequests] requests in its life (one client per process, so per run): the next one
 * is a [GitHubException] and is never sent, so a repo's own text cannot make a run ask without end ([MAX_REQUESTS] says how many
 * and why). The client is never closed: the CLI's process ends with its run (a long-lived poll, M1-5, must close it).
 */
class KtorGitHub internal constructor(
    private val client: HttpClient,
    private val token: String?,
    private val baseUrl: String = API,
    private val maxAnswerBytes: Int = MAX_ANSWER_BYTES,
    private val maxRequests: Int = MAX_REQUESTS,
) : GitHub {
    private val host = Url(baseUrl).host
    private val spent = AtomicInteger()

    override fun defaultBranch(repo: GitHubRepo): String {
        val body = getOrNull("/repos/$repo") ?: throw GitHubException("GitHub has no repository $repo, or it is private")
        return json.decodeFromString(RepoDto.serializer(), body).defaultBranch
    }

    override fun file(repo: GitHubRepo, path: String, ref: String): String? =
        getOrNull("/repos/$repo/contents/$path", mapOf("ref" to ref), accept = RAW)

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? =
        getOrNull(
            "/repos/$repo/actions/workflows/$workflow/runs",
            mapOf("branch" to branch, "status" to "success", "per_page" to limit.toString()),
        )?.let { body ->
            json.decodeFromString(RunsDto.serializer(), body).runs.map { WorkflowRun(it.id, Instant.parse(it.createdAt)) }
        }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> =
        json.decodeFromString(JobsDto.serializer(), get("/repos/$repo/actions/runs/$runId/jobs", mapOf("per_page" to "100")))
            .jobs.map { Job(it.name, it.conclusion, it.startedAt?.let(Instant::parse), it.completedAt?.let(Instant::parse)) }

    // The issues endpoint lists pull requests too, each with a `pull_request` key; an issue has none.
    override fun openPullRequests(repo: GitHubRepo, author: String, limit: Int): List<PullRequest> {
        require(limit in 1..MAX_PAGE) { "a pull request listing is 1 to $MAX_PAGE long" }
        val query = mapOf(
            "creator" to author,
            "state" to "open",
            "sort" to "created",
            "direction" to "asc",
            "per_page" to limit.toString(),
        )
        return json.decodeFromString(ListSerializer(IssueDto.serializer()), get("/repos/$repo/issues", query))
            .filter { it.pullRequest != null }
            .map { PullRequest(it.number, it.title, Instant.parse(it.createdAt)) }
    }

    override fun releases(repo: GitHubRepo, limit: Int): List<Release>? {
        require(limit in 1..MAX_PAGE) { "a release listing is 1 to $MAX_PAGE long" }
        return getOrNull("/repos/$repo/releases", mapOf("per_page" to limit.toString()))?.let { body ->
            json.decodeFromString(ListSerializer(ReleaseDto.serializer()), body).mapNotNull { it.release() }
        }
    }

    override fun release(repo: GitHubRepo, tag: String): Release? {
        require(TAG.matches(tag) && tag != "." && tag != "..") { "a release tag is one path segment of letters, digits, '.', '_' and '-'" }
        return getOrNull("/repos/$repo/releases/tags/$tag")?.let { json.decodeFromString(ReleaseDto.serializer(), it).release() }
    }

    /** The body of a GET of a resource that must exist. */
    private fun get(path: String, query: Map<String, String>): String =
        getOrNull(path, query) ?: throw GitHubException("GitHub answered 404 for $path")

    /** The body of a GET, or null on a 404; any other refusal throws [GitHubException]. */
    private fun getOrNull(path: String, query: Map<String, String> = emptyMap(), accept: String = JSON): String? =
        runBlocking {
            if (spent.incrementAndGet() > maxRequests) {
                throw GitHubException("the budget of $maxRequests GitHub requests is used up (asking $host)")
            }
            // Read inside execute: a saved response (client.get) holds the whole body in memory before any bound could apply.
            client.prepareRequest(baseUrl + path) {
                query.forEach { (name, value) -> parameter(name, value) }
                header("Accept", accept)
                header("X-GitHub-Api-Version", API_VERSION)
                header("User-Agent", USER_AGENT)
                token?.let { header("Authorization", "Bearer $it") }
            }.execute { response ->
                when {
                    response.status.isSuccess() -> response.boundedText(maxAnswerBytes)
                        ?: throw GitHubException("$host sent an answer over the ${describeBound(maxAnswerBytes)} bound")
                    response.status == HttpStatusCode.NotFound -> null
                    else -> throw GitHubException(refusal(path, response))
                }
            }
        }

    private fun refusal(path: String, response: HttpResponse): String =
        if (response.headers["x-ratelimit-remaining"] == "0") {
            "GitHub's API rate limit is used up (${response.status.value} for $path); a token raises it to 5000 requests an hour"
        } else {
            "GitHub answered ${response.status.value} for $path"
        }

    companion object {
        const val API = "https://api.github.com"

        /** The REST API version the DTOs below follow; it is also each result's provenance. */
        const val API_VERSION = "2022-11-28"
        private const val JSON = "application/vnd.github+json"
        private const val RAW = "application/vnd.github.raw+json"
        private const val USER_AGENT = "anubis"
        private const val MAX_PAGE = 100
        private val TAG = Regex("[A-Za-z0-9._-]{1,100}")
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val REQUEST_TIMEOUT_MS = 30_000L
        private val json = Json { ignoreUnknownKeys = true }

        /** The production [GitHub]: [httpClient] with [token], or anonymous when there is none. */
        fun connect(token: String?): GitHub = KtorGitHub(httpClient(), token)

        /** The production client: OkHttp, no redirects, no retries, bounded times. */
        internal fun httpClient(): HttpClient = HttpClient(OkHttp) {
            followRedirects = false
            engine {
                preconfigured = OkHttpClient.Builder()
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .retryOnConnectionFailure(false)
                    .build()
            }
            install(HttpTimeout) {
                connectTimeoutMillis = CONNECT_TIMEOUT_MS
                requestTimeoutMillis = REQUEST_TIMEOUT_MS
            }
        }
    }
}

@Serializable
private data class RepoDto(@SerialName("default_branch") val defaultBranch: String)

@Serializable
private data class RunsDto(@SerialName("workflow_runs") val runs: List<RunDto>)

@Serializable
private data class RunDto(val id: Long, @SerialName("created_at") val createdAt: String)

@Serializable
private data class JobsDto(val jobs: List<JobDto>)

@Serializable
private data class JobDto(
    val name: String,
    val conclusion: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
)

/** A release as the API lists it; a draft, or one without a publication date, is not a release anybody can use. */
@Serializable
private data class ReleaseDto(
    @SerialName("tag_name") val tag: String,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String? = null,
) {
    fun release(): Release? = publishedAt?.takeUnless { draft }?.let { Release(tag, prerelease, Instant.parse(it)) }
}

@Serializable
private data class IssueDto(
    val number: Int,
    val title: String,
    @SerialName("created_at") val createdAt: String,
    @SerialName("pull_request") val pullRequest: JsonElement? = null,
)
