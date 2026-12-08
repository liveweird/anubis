package ch.nokillswit.anubis.toadie

import ch.nokillswit.anubis.http.boundedText
import ch.nokillswit.anubis.http.describeBound
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RunId
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.IOException

/** A 6.8 answer holds at most 200 items and a 6.9 answer at most 200 outcomes: 8 MiB bounds either, counted after decoding. */
private const val MAX_ANSWER_BYTES = 8 * 1024 * 1024

/** An error body is an RFC 9457 problem document, of which only the `detail` (300 characters) is shown: 64 KiB bounds it. */
private const val MAX_PROBLEM_BYTES = 64 * 1024

/**
 * [Toadie] over `/integration/conformance/v1` with Ktor, the `report` key as `Authorization: Bearer`. The client follows no
 * redirect, so the key goes to [baseUrl] only, and refusals are read the way Toadie's reference runner (`report.sh`) reads them.
 * An answer is read as far as [maxAnswerBytes] decoded bytes and an error body as far as [maxProblemBytes]; a longer one is a
 * [ToadieException] naming the host and the bound, never the body.
 */
class KtorToadie internal constructor(
    private val client: HttpClient,
    private val key: String,
    private val baseUrl: String,
    private val maxAnswerBytes: Int = MAX_ANSWER_BYTES,
    private val maxProblemBytes: Int = MAX_PROBLEM_BYTES,
) : Toadie {
    private val host = Url(baseUrl).host

    override fun due(checkId: PackId, limit: Int): List<DueItem> {
        require(limit in 1..Toadie.MAX_ROWS) { "a due-work limit is 1–${Toadie.MAX_ROWS}" }
        val body = call(DUE) {
            parameter("checkId", checkId.value)
            parameter("limit", limit)
        }
        return decode(DUE) { json.decodeFromString(DueDto.serializer(), body) }.items.map { item ->
            val entity = item.entity
            DueItem(item.rule, DueEntity(entity.id, entity.blueprint, entity.identifier, entity.repository), item.reason)
        }
    }

    override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
        require(rows.size in 1..Toadie.MAX_ROWS) { "a report carries 1–${Toadie.MAX_ROWS} rows" }
        val request = ResultsRequestDto(runId.value, rows.map(::row))
        val body = call(RESULTS, post = true) {
            contentType(ContentType.Application.Json)
            setBody(json.encodeToString(ResultsRequestDto.serializer(), request))
        }
        val outcomes = decode(RESULTS) { json.decodeFromString(ResultsResponseDto.serializer(), body) }.results
            .map { RowOutcome(it.index, RowStatus.of(it.status), it.detail) }
        if (outcomes.map { it.index } != rows.indices.toList()) {
            throw ToadieException(
                "Toadie's answer does not match the request (${outcomes.size} outcome(s) for ${rows.size} row(s), or out of order); " +
                    "the rows may be stored all the same",
            )
        }
        return outcomes
    }

    private fun row(row: ResultRow) = ResultRowDto(
        rule = row.rule,
        checkId = row.checkId.value,
        entity = EntityDto(id = (row.entity as? EntityRef.ById)?.id, repository = (row.entity as? EntityRef.ByRepository)?.repository),
        verdict = row.verdict.name,
        checkedAt = row.checkedAt.toEpochMilli(),
        evidenceUrl = row.evidenceUrl,
        message = row.message,
    )

    private fun call(path: String, post: Boolean = false, configure: HttpRequestBuilder.() -> Unit): String = runBlocking {
        try {
            // Read inside execute: a saved response (client.get) holds the whole body in memory before any bound could apply.
            client.prepareRequest(baseUrl + path) {
                method = if (post) HttpMethod.Post else HttpMethod.Get
                prepare(configure)
            }.execute { response ->
                if (!response.status.isSuccess()) throw ToadieException(refusal(path, response), status = response.status.value)
                response.boundedText(maxAnswerBytes) ?: throw ToadieException(overBound(maxAnswerBytes) + if (post) ACCEPTED else "")
            }
        } catch (e: NotOnPrivateNetworkException) {
            // The DNS bound says why in its own words (a name and a range, never the key).
            throw ToadieException("Toadie at $baseUrl could not be reached (${e.message})", e)
        } catch (e: IOException) {
            // Connection refused, a time-out (Ktor's are IOExceptions too): the message names the URL, never the key.
            throw ToadieException("Toadie at $baseUrl could not be reached (${e.javaClass.simpleName})", e)
        }
    }

    private fun overBound(bound: Int) = "Toadie at $host sent an answer over the ${describeBound(bound)} bound"

    private fun HttpRequestBuilder.prepare(configure: HttpRequestBuilder.() -> Unit) {
        header("Accept", "application/json")
        header("Authorization", "Bearer $key")
        configure()
    }

    /** Parses an answer; a body that does not follow the contract (a `SerializationException` is one) is a [ToadieException]. */
    private fun <T> decode(path: String, block: () -> T): T = try {
        block()
    } catch (e: IllegalArgumentException) {
        throw ToadieException("Toadie's answer to $path could not be read (${e.javaClass.simpleName})", e)
    }

    /** One line, as `report.sh` says it: the status, what it usually means, and the problem document's `detail`. */
    private suspend fun refusal(path: String, response: HttpResponse): String {
        val code = response.status.value
        val meaning = MEANINGS[code]
        val retryAfter = response.headers["Retry-After"]?.takeIf { it.all(Char::isDigit) }
        val note = when {
            meaning != null -> " ($meaning)"
            retryAfter != null -> " (Retry-After: $retryAfter seconds)"
            else -> ""
        }
        val head = "Toadie answered $code for $path$note"
        val body = response.boundedText(maxProblemBytes) ?: return "$head; ${overBound(maxProblemBytes)}"
        val detail = problemDetail(body)
        return if (detail == null) head else "$head: $detail"
    }

    companion object {
        /** A 6.9 answer that cannot be read says so as the mismatch in [report] does: the POST was accepted. */
        private const val ACCEPTED = "; the rows may be stored all the same"
        private const val PREFIX = "/integration/conformance/v1"
        private const val DUE = "$PREFIX/due"
        private const val RESULTS = "$PREFIX/results"
        private const val MAX_DETAIL = 300
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val REQUEST_TIMEOUT_MS = 10_000L
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }
        private val MEANINGS = mapOf(
            400 to "the request was malformed",
            401 to "the key is missing, unknown or revoked",
            403 to "the key is not a report key, or not bound to this check id",
            404 to "the URL is wrong, or conformance is not enabled",
            413 to "the request is too large",
        )

        /** The production client for the Toadie at [baseUrl] (see [ToadieUrl.onComposeNetwork]) with the `report` [key]. */
        fun connect(baseUrl: String, key: String): Toadie {
            val url = ToadieUrl.onComposeNetwork(baseUrl)
            return KtorToadie(httpClient(dnsFor(url)), key, url)
        }

        /**
         * The names of [url] resolve through [PrivateNetworkDns] when it is plain http (a container's name or this machine); https is
         * held by its certificate, so its DNS is the system's. The scheme is read in any case: the URL keeps what the user typed.
         */
        internal fun dnsFor(url: String): Dns = if (url.lowercase().startsWith("http://")) PrivateNetworkDns() else Dns.SYSTEM

        /** OkHttp, no redirects, no retries; the contract's times: connect 5 s, the whole call 10 s; names resolved by [dns]. */
        internal fun httpClient(dns: Dns = Dns.SYSTEM): HttpClient = HttpClient(OkHttp) {
            followRedirects = false
            expectSuccess = false
            engine {
                preconfigured = OkHttpClient.Builder()
                    .dns(dns)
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

        /** An RFC 9457 problem document's `detail`, printable and bounded, or null. */
        internal fun problemDetail(body: String): String? {
            val element = runCatching { json.parseToJsonElement(body) }.getOrNull()
            val detail = (element as? JsonObject)?.get("detail") as? JsonPrimitive
            if (detail == null || !detail.isString) return null
            val clean = detail.content.filter { it in ' '..'~' }.trim().take(MAX_DETAIL)
            return if (clean.isEmpty()) null else clean
        }
    }
}

@Serializable
private data class DueDto(val items: List<DueItemDto>)

@Serializable
private data class DueItemDto(val rule: String, val entity: DueEntityDto, val reason: String)

@Serializable
private data class DueEntityDto(val id: Long, val blueprint: String, val identifier: String, val repository: String? = null)

@Serializable
private data class ResultsRequestDto(val runId: String, val results: List<ResultRowDto>)

@Serializable
private data class ResultRowDto(
    val rule: String,
    val checkId: String,
    val entity: EntityDto,
    val verdict: String,
    val checkedAt: Long,
    val evidenceUrl: String? = null,
    val message: String? = null,
)

@Serializable
private data class EntityDto(val id: Long? = null, val repository: String? = null)

@Serializable
private data class ResultsResponseDto(val results: List<RowResultDto>)

@Serializable
private data class RowResultDto(val index: Int, val status: String, val detail: String? = null)
