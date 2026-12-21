package ch.nokillswit.anubis.github

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import java.time.Duration
import java.time.Instant

/**
 * The most requests one client sends to GitHub in its life, every call counted (a release by tag too). What a normal run asks, from
 * the checks' code paths: per repo, the build-time checks ask the default branch (1), the budgets file (1), the runs of up to
 * three workflows (3, or 6 when the two checks' windows differ) and the jobs of each of their newest 20 runs (at most 60), and
 * the Dependabot check one list (1): about 75. `deps.v2` adds the Gradle releases (one list, shared by every repo through the
 * run's memo) and one list per distinct action repository (shared too: about 15 for the family), plus one request per exact
 * version outside the newest hundred releases (none today). `coverage` adds at most 17 a repo (the default branch's is the memo's):
 * one listing of the default branch's push runs, at most five look-ups of a run's artifact, at most five checks that a run's commit
 * is on the branch, and the two requests of each of at most three downloads. `test-times` shares those artifacts with `coverage`
 * (`CiReports`), so the two together add at most 17 a repo too. `flake-rate` adds at most 43 a repo (the default branch's is the
 * memo's): one listing of the completed runs of each of the three workflows (none is the build-time checks', which list the
 * successful runs) and one look at the attempts of each run that passed on a re-run, 40 at most (a repo with more is an `ERROR`
 * before any is asked); the family's eight spent 53 in all on 2026-12-13. Eight repos in one run are about 650 requests, about
 * 790 with `coverage` (136 more) and at most about 1,134 with `flake-rate` too (344 more). 3,000 is over two and a half times
 * that and below the 5,000 an hour a token may send, so a run that spends it ends with this error, not with GitHub's rate
 * limit. The check that meets it is an `ERROR`.
 */
const val MAX_REQUESTS = 3_000

/**
 * [GitHub] over its REST API with Ktor, through the [api] connection it shares with [KtorGitHubArtifacts] (the token, the one
 * redirect-free client, the bounds and the budget). The client is never closed: the CLI's process ends with its run (a long-lived
 * poll, M1-5, must close it).
 */
class KtorGitHub internal constructor(private val api: GitHubApi) : GitHub {
    override fun defaultBranch(repo: GitHubRepo): String {
        val body = api.getOrNull("/repos/$repo") ?: throw GitHubException("GitHub has no repository $repo, or it is private")
        return json.decodeFromString(RepoDto.serializer(), body).defaultBranch
    }

    override fun file(repo: GitHubRepo, path: String, ref: String): String? =
        api.getOrNull("/repos/$repo/contents/$path", mapOf("ref" to ref), accept = RAW)

    override fun successfulRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<WorkflowRun>? =
        api.getOrNull(
            "/repos/$repo/actions/workflows/$workflow/runs",
            mapOf("branch" to branch, "status" to "success", "per_page" to limit.toString()),
        )?.let { body ->
            json.decodeFromString(RunsDto.serializer(), body).runs.map { WorkflowRun(it.id, Instant.parse(it.createdAt)) }
        }

    override fun jobs(repo: GitHubRepo, runId: Long): List<Job> =
        json.decodeFromString(JobsDto.serializer(), api.get("/repos/$repo/actions/runs/$runId/jobs", mapOf("per_page" to "100")))
            .jobs.map { Job(it.name, it.conclusion, it.startedAt?.let(Instant::parse), it.completedAt?.let(Instant::parse)) }

    override fun completedRuns(repo: GitHubRepo, workflow: String, branch: String, limit: Int): List<CompletedRun>? {
        require(limit in 1..MAX_PAGE) { "a run listing is 1 to $MAX_PAGE long" }
        val query = mapOf("branch" to branch, "status" to "completed", "per_page" to limit.toString())
        return api.getOrNull("/repos/$repo/actions/workflows/$workflow/runs", query)?.let { body ->
            json.decodeFromString(CompletedRunsDto.serializer(), body).runs.map { it.run() }
        }
    }

    // filter=all: the jobs of every attempt (GitHub's default, latest, lists only the last attempt's).
    override fun attemptJobs(repo: GitHubRepo, runId: Long): AttemptJobs {
        val query = mapOf("filter" to "all", "per_page" to MAX_PAGE.toString())
        val listed = json.decodeFromString(AttemptJobsDto.serializer(), api.get("/repos/$repo/actions/runs/$runId/jobs", query))
        return AttemptJobs(listed.total, listed.jobs.map { it.job() })
    }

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
        return json.decodeFromString(ListSerializer(IssueDto.serializer()), api.get("/repos/$repo/issues", query))
            .filter { it.pullRequest != null }
            .map { PullRequest(it.number, it.title, Instant.parse(it.createdAt)) }
    }

    override fun releases(repo: GitHubRepo, limit: Int): List<Release>? {
        require(limit in 1..MAX_PAGE) { "a release listing is 1 to $MAX_PAGE long" }
        return api.getOrNull("/repos/$repo/releases", mapOf("per_page" to limit.toString()))?.let { body ->
            json.decodeFromString(ListSerializer(ReleaseDto.serializer()), body).mapNotNull { it.release() }
        }
    }

    override fun release(repo: GitHubRepo, tag: String): Release? {
        require(TAG.matches(tag) && tag != "." && tag != "..") { "a release tag is one path segment of letters, digits, '.', '_' and '-'" }
        return api.getOrNull("/repos/$repo/releases/tags/$tag")?.let { json.decodeFromString(ReleaseDto.serializer(), it).release() }
    }

    companion object {
        const val API = "https://api.github.com"

        /** The REST API version the DTOs below follow; it is also each result's provenance. */
        const val API_VERSION = "2022-11-28"
        internal const val USER_AGENT = "anubis"
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val REQUEST_TIMEOUT_MS = 30_000L

        /** An artifact of up to 32 MiB from the storage takes longer than an API answer: the whole request, not the silence, is bounded. */
        private const val STORAGE_REQUEST_TIMEOUT_MS = 120_000L

        /**
         * The production clients of GitHub, one connection (its token, its budget): the checks' [GitHub], and the artifacts' own
         * [GitHubActionsArtifacts], whose storage gets a client of its own.
         */
        fun connect(token: String?): GitHubConnection {
            val api = GitHubApi(httpClient(), token)
            return GitHubConnection(KtorGitHub(api), KtorGitHubArtifacts(api, httpClient(STORAGE_REQUEST_TIMEOUT_MS)))
        }

        /** The production client: OkHttp, no redirects, no retries, bounded times (the whole request ends within [requestTimeoutMs]). */
        internal fun httpClient(requestTimeoutMs: Long = REQUEST_TIMEOUT_MS): HttpClient = HttpClient(OkHttp) {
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
                requestTimeoutMillis = requestTimeoutMs
            }
        }
    }
}

/** What [KtorGitHub.connect] opens: the two views of one GitHub connection, which spend one request budget. */
class GitHubConnection(val github: GitHub, val artifacts: GitHubActionsArtifacts)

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

@Serializable
private data class CompletedRunsDto(@SerialName("workflow_runs") val runs: List<CompletedRunDto>)

@Serializable
private data class CompletedRunDto(
    val id: Long,
    @SerialName("created_at") val createdAt: String,
    val conclusion: String? = null,
    @SerialName("run_attempt") val attempt: Int,
    @SerialName("head_sha") val headSha: String,
    @SerialName("head_branch") val headBranch: String? = null,
    val event: String,
) {
    fun run() = CompletedRun(id, Instant.parse(createdAt), conclusion, attempt, headSha, headBranch, event)
}

@Serializable
private data class AttemptJobsDto(@SerialName("total_count") val total: Int, val jobs: List<AttemptJobDto>)

/** A job as the API lists it; the first of its steps that failed is where it broke (the steps after it are skipped or clean up). */
@Serializable
private data class AttemptJobDto(
    val name: String,
    @SerialName("run_attempt") val attempt: Int,
    val conclusion: String? = null,
    @SerialName("started_at") val startedAt: String? = null,
    @SerialName("completed_at") val completedAt: String? = null,
    val steps: List<StepDto> = emptyList(),
) {
    fun job(): AttemptJob {
        val started = startedAt?.let(Instant::parse)
        val completed = completedAt?.let(Instant::parse)
        // A job queued and cancelled before a runner took it may carry both times and no step that started: it never ran.
        val ran = if (started != null && completed != null && steps.any { it.startedAt != null }) {
            Duration.between(started, completed).takeUnless { it.isNegative }
        } else {
            null
        }
        return AttemptJob(attempt, name, conclusion, first("failure"), ran, first("cancelled"))
    }

    /** The name of the first step that ended in [conclusion]. */
    private fun first(conclusion: String) = steps.firstOrNull { it.conclusion == conclusion }?.name
}

@Serializable
private data class StepDto(val name: String, val conclusion: String? = null, @SerialName("started_at") val startedAt: String? = null)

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
