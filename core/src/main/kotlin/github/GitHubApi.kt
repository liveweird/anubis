package ch.nokillswit.anubis.github

import ch.nokillswit.anubis.http.boundedText
import ch.nokillswit.anubis.http.describeBound
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import java.util.concurrent.atomic.AtomicInteger

/** A page of 100 jobs is a few hundred KB, a raw file a budgets file or a workflow: 16 MiB bounds any answer, counted after decoding. */
private const val MAX_ANSWER_BYTES = 16 * 1024 * 1024

internal const val MAX_PAGE = 100
internal val TAG = Regex("[A-Za-z0-9._-]{1,100}")
internal val json = Json { ignoreUnknownKeys = true }

internal const val JSON = "application/vnd.github+json"
internal const val RAW = "application/vnd.github.raw+json"

/**
 * The one connection to GitHub's API that [KtorGitHub] and [KtorGitHubArtifacts] share: the [client], the [token] and the request
 * budget. Sends the token as `Authorization: Bearer`, when there is one, and only to [baseUrl] (outside tests, always
 * [KtorGitHub.API]): the client follows no redirect, so the token cannot be carried to another host. An answer is read as far as the
 * bound of [maxAnswerBytes] decoded bytes (16 MiB outside tests); a longer one is a [GitHubException]. At most [maxRequests]
 * requests are sent in its life, whoever asks (one connection per process, so per run): the next one is a [GitHubException] and is
 * never sent, so a repo's own text cannot make a run ask without end ([MAX_REQUESTS] says how many and why).
 */
internal class GitHubApi(
    private val client: HttpClient,
    private val token: String?,
    private val baseUrl: String = KtorGitHub.API,
    private val maxAnswerBytes: Int = MAX_ANSWER_BYTES,
    private val maxRequests: Int = MAX_REQUESTS,
) {
    private val host = Url(baseUrl).host
    private val spent = AtomicInteger()

    /** Counts one request against the budget; the one that is over it is a [GitHubException] and is never sent. */
    fun spend() {
        if (spent.incrementAndGet() > maxRequests) {
            throw GitHubException("the budget of $maxRequests GitHub requests is used up (asking $host)")
        }
    }

    /** The body of a GET of a resource that must exist. */
    fun get(path: String, query: Map<String, String>): String =
        getOrNull(path, query) ?: throw GitHubException("GitHub answered 404 for $path")

    /** The body of a GET, or null on a 404; any other refusal throws [GitHubException]. */
    fun getOrNull(path: String, query: Map<String, String> = emptyMap(), accept: String = JSON): String? =
        send(path, query, accept) { response ->
            when {
                response.status.isSuccess() -> response.boundedText(maxAnswerBytes)
                    ?: throw GitHubException("$host sent an answer over the ${describeBound(maxAnswerBytes)} bound")
                response.status == HttpStatusCode.NotFound -> null
                else -> throw GitHubException(refusal(path, response))
            }
        }

    /** One request of the budget to [path], whose answer [read] reads inside the call, so a bound applies before the body is kept. */
    fun <T> send(path: String, query: Map<String, String> = emptyMap(), accept: String = JSON, read: suspend (HttpResponse) -> T): T =
        runBlocking {
            spend()
            // Read inside execute: a saved response (client.get) holds the whole body in memory before any bound could apply.
            client.prepareRequest(baseUrl + path) {
                query.forEach { (name, value) -> parameter(name, value) }
                header("Accept", accept)
                header("X-GitHub-Api-Version", KtorGitHub.API_VERSION)
                header("User-Agent", KtorGitHub.USER_AGENT)
                token?.let { header("Authorization", "Bearer $it") }
            }.execute { response -> read(response) }
        }

    fun refusal(path: String, response: HttpResponse): String =
        if (response.headers["x-ratelimit-remaining"] == "0") {
            "GitHub's API rate limit is used up (${response.status.value} for $path); a token raises it to 5000 requests an hour"
        } else {
            "GitHub answered ${response.status.value} for $path"
        }
}
