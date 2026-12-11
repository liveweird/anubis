package ch.nokillswit.anubis.registry

import ch.nokillswit.anubis.http.boundedText
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import java.io.IOException

private const val USER_AGENT = "anubis"

private val RETRY_AFTER = Regex("^[0-9]{1,6}$")

/** What a client asked once, answered or failed: both are remembered for the life of the client (one question, one request). */
internal class Memo<T> {
    private val answers = HashMap<String, Result<T>>()

    fun of(key: String, ask: () -> T): T = answers.getOrPut(key) {
        try {
            Result.success(ask())
        } catch (e: RegistryException) {
            Result.failure(e)
        }
    }.getOrThrow()
}

/**
 * One request to a public registry at a time: counted against the shared [RequestBudget] before it is sent, sent with no
 * redirect followed and no retry (the client's flags), and answered as the registry clients read every answer: 2xx is read by
 * the caller, a status the caller names as [Access.missing] (404 unless said otherwise) is `null`, anything else (a 3xx, a 429, a 5xx)
 * is a [RegistryException] naming the host and the status.
 */
internal class RegistryCall(private val client: HttpClient, private val budget: RequestBudget, baseUrl: String) {
    private val base = baseUrl.trimEnd('/')
    private val host = Url(baseUrl).host

    /**
     * The result of [read] on a 2xx answer to [path], or null on a status of [Access.missing]; [RegistryException] on anything else
     * or no answer.
     */
    fun <T> request(
        path: String,
        head: Boolean,
        accept: String,
        access: Access = Access(),
        read: suspend (HttpResponse) -> T,
    ): T? {
        budget.spend(host)
        return runBlocking {
            try {
                client.prepareRequest(base + path) {
                    method = if (head) HttpMethod.Head else HttpMethod.Get
                    header(HttpHeaders.Accept, accept)
                    header(HttpHeaders.UserAgent, USER_AGENT)
                    access.bearer?.let { header(HttpHeaders.Authorization, "Bearer $it") }
                }.execute { response -> answer(response, access.missing, read) }
            } catch (e: IOException) {
                // Connection refused, a time-out (Ktor's are IOExceptions too): the host, never the path.
                throw RegistryException("$host could not be reached (${e.javaClass.simpleName})", e)
            }
        }
    }

    private suspend fun <T> answer(response: HttpResponse, missing: Set<HttpStatusCode>, read: suspend (HttpResponse) -> T): T? = when {
        response.status.isSuccess() -> read(response)
        response.status in missing -> null
        response.status == HttpStatusCode.TooManyRequests -> {
            val wait = response.headers[HttpHeaders.RetryAfter]?.takeIf { RETRY_AFTER.matches(it) }
            throw RegistryException("$host answered 429, it is rate limiting${wait?.let { " (retry after $it s)" }.orEmpty()}")
        }
        else -> throw RegistryException(
            "$host answered ${response.status.value}, which is not read (no redirect is followed, no retry made)",
        )
    }
}

/**
 * What a request may carry and what it reads as "no such thing": a [bearer] token, sent as the `Authorization` header to the one
 * host the call was built for and never named in a message, and the statuses that are [missing] (a 404 unless said otherwise).
 */
internal data class Access(val bearer: String? = null, val missing: Set<HttpStatusCode> = setOf(HttpStatusCode.NotFound)) {
    /** Never the token: a call that is logged or put in a message must not carry it. */
    override fun toString(): String = "Access(bearer=${if (bearer == null) "none" else "***"}, missing=$missing)"
}

/** The body as text; [AnswerOverBound] when it is longer than [max] bytes (decoded: a gzip bomb is as large as it unpacks to). */
internal suspend fun HttpResponse.boundedAnswer(max: Int): String = boundedText(max) ?: throw AnswerOverBound(max)
