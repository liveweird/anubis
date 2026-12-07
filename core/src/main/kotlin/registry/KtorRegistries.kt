package ch.nokillswit.anubis.registry

import ch.nokillswit.anubis.github.KtorGitHub
import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.isSuccess
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.runBlocking
import kotlinx.io.readByteArray
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.io.IOException
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** `maven-metadata.xml` is a few KiB even for a module with hundreds of versions; 2 MiB is a generous bound. */
private const val MAX_METADATA_BYTES = 2 * 1024 * 1024

/** A full packument carries every version's manifest (vite's is 39 MB); 64 MiB bounds it, counted after decoding. */
private const val MAX_PACKUMENT_BYTES = 64 * 1024 * 1024

private const val MAX_NAME_LENGTH = 214
private const val USER_AGENT = "anubis"

private val RETRY_AFTER = Regex("^[0-9]{1,6}$")

private val GROUP = Regex("^[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*$")
private val ARTIFACT = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*$")
private val MAVEN_VERSION_SEGMENT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
private val NPM_NAME = Regex("^(@[A-Za-z0-9][A-Za-z0-9._-]*/)?[A-Za-z0-9][A-Za-z0-9._-]*$")
private val VERSIONS_BLOCK = Regex("<versions>(.*?)</versions>", RegexOption.DOT_MATCHES_ALL)
private val VERSION_TAG = Regex("<version>\\s*([^<\\s]+)\\s*</version>")

/** What a client asked once, answered or failed: both are remembered for the life of the client (one question, one request). */
private class Memo<T> {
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
 * the caller, 404 is `null`, anything else (a 3xx, a 429, a 5xx) is a [RegistryException] naming the host and the status.
 */
private class RegistryCall(private val client: HttpClient, private val budget: RequestBudget, baseUrl: String) {
    private val base = baseUrl.trimEnd('/')
    private val host = Url(baseUrl).host

    /** The result of [read] on a 2xx answer to [path], or null on a 404; [RegistryException] on anything else or no answer. */
    fun <T> request(path: String, head: Boolean, accept: String, read: suspend (HttpResponse) -> T): T? {
        budget.spend(host)
        return runBlocking {
            try {
                client.prepareRequest(base + path) {
                    method = if (head) HttpMethod.Head else HttpMethod.Get
                    header(HttpHeaders.Accept, accept)
                    header(HttpHeaders.UserAgent, USER_AGENT)
                }.execute { response -> answer(response, read) }
            } catch (e: IOException) {
                // Connection refused, a time-out (Ktor's are IOExceptions too): the host, never the path.
                throw RegistryException("$host could not be reached (${e.javaClass.simpleName})", e)
            }
        }
    }

    private suspend fun <T> answer(response: HttpResponse, read: suspend (HttpResponse) -> T): T? = when {
        response.status.isSuccess() -> read(response)
        response.status == HttpStatusCode.NotFound -> null
        response.status == HttpStatusCode.TooManyRequests -> {
            val wait = response.headers[HttpHeaders.RetryAfter]?.takeIf { RETRY_AFTER.matches(it) }
            throw RegistryException("$host answered 429, it is rate limiting${wait?.let { " (retry after $it s)" }.orEmpty()}")
        }
        else -> throw RegistryException(
            "$host answered ${response.status.value}, which is not read (no redirect is followed, no retry made)",
        )
    }
}

/** The body as text; [AnswerOverBound] when it is longer than [max] bytes (decoded: a gzip bomb is as large as it unpacks to). */
private suspend fun HttpResponse.boundedText(max: Int): String {
    val bytes = bodyAsChannel().readBuffer(max.toLong() + 1).readByteArray()
    if (bytes.size > max) throw AnswerOverBound(max)
    return bytes.decodeToString()
}

private val MavenModule.isSafe: Boolean
    get() = GROUP.matches(group) && ARTIFACT.matches(artifact) && group.length <= MAX_NAME_LENGTH && artifact.length <= MAX_NAME_LENGTH

/**
 * [MavenRepository] over Maven Central's repository layout: the versions from `maven-metadata.xml`, a version's release time
 * from the `Last-Modified` of its `.pom` (it equals the time Central's search records, to the second). Only [baseUrl] is
 * asked, and only for a coordinate that fits the Maven grammar, so nothing from a repo can steer a request elsewhere. Each
 * question is asked once; the answer or the failure is remembered. Requests go one at a time.
 */
class KtorMavenCentral internal constructor(
    client: HttpClient,
    budget: RequestBudget,
    baseUrl: String = CENTRAL,
    private val maxMetadataBytes: Int = MAX_METADATA_BYTES,
) : MavenRepository {
    private val call = RegistryCall(client, budget, baseUrl)
    private val listed = Memo<List<String>?>()
    private val dated = Memo<Instant?>()

    @Synchronized
    override fun versions(module: MavenModule): List<String>? =
        if (module.isSafe) listed.of("$module") { fetchVersions(module) } else null

    @Synchronized
    override fun publishedAt(module: MavenModule, version: String): Instant? =
        if (module.isSafe && MAVEN_VERSION_SEGMENT.matches(version) && version.length <= MAX_NAME_LENGTH) {
            dated.of("$module:$version") { fetchPublishedAt(module, version) }
        } else {
            null
        }

    private fun directory(module: MavenModule) = "/${module.group.replace('.', '/')}/${module.artifact}"

    private fun fetchVersions(module: MavenModule): List<String>? =
        call.request("${directory(module)}/maven-metadata.xml", head = false, accept = "application/xml") {
            it.boundedText(maxMetadataBytes)
        }?.let { xml ->
            val block = VERSIONS_BLOCK.find(xml)?.let { it.groupValues[1] }.orEmpty()
            VERSION_TAG.findAll(block).map { it.groupValues[1] }.toList().takeIf { it.isNotEmpty() }
        }

    private fun fetchPublishedAt(module: MavenModule, version: String): Instant? =
        call.request("${directory(module)}/$version/${module.artifact}-$version.pom", head = true, accept = "*/*") { response ->
            val stamp = response.headers[HttpHeaders.LastModified]
            try {
                ZonedDateTime.parse(stamp.orEmpty(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
            } catch (e: DateTimeParseException) {
                throw RegistryException("Central sent no usable Last-Modified for $module:$version", e)
            }
        }

    companion object {
        const val CENTRAL = "https://repo1.maven.org/maven2"

        /** The production client of Maven Central: the family's outbound client (OkHttp, no redirects, no retries, bounded times). */
        fun connect(budget: RequestBudget): MavenRepository = KtorMavenCentral(KtorGitHub.httpClient(), budget)
    }
}

/**
 * [NpmRegistry] over the public registry's packuments (the full document: only it carries `time`). The name is checked
 * against npm's grammar before it enters a path, a scoped name's slash is sent as `%2F`, and the answer is read as far as
 * [MAX_PACKUMENT_BYTES] decoded bytes (the client keeps gzip, OkHttp's own). Each question is asked once, and requests go one at a time.
 */
class KtorNpmRegistry internal constructor(
    client: HttpClient,
    budget: RequestBudget,
    baseUrl: String = REGISTRY,
    private val maxPackumentBytes: Int = MAX_PACKUMENT_BYTES,
) : NpmRegistry {
    private val call = RegistryCall(client, budget, baseUrl)
    private val packuments = Memo<NpmPackument?>()

    @Synchronized
    override fun packument(name: String): NpmPackument? =
        if (NPM_NAME.matches(name) && name.length <= MAX_NAME_LENGTH) packuments.of(name) { fetch(name) } else null

    private fun fetch(name: String): NpmPackument? =
        call.request("/${name.replace("/", "%2F")}", head = false, accept = "application/json") {
            it.boundedText(maxPackumentBytes)
        }?.let { body -> decode(name, body) }

    private fun decode(name: String, body: String): NpmPackument {
        val dto = try {
            json.decodeFromString(PackumentDto.serializer(), body)
        } catch (e: SerializationException) {
            throw RegistryException("npm sent something that is not a packument for $name", e)
        }
        val published = (dto.time - setOf("created", "modified")).mapNotNull { (version, stamp) ->
            text(stamp)?.let(::instant)?.let { version to it }
        }.toMap()
        return NpmPackument(dto.distTags["latest"]?.let(::text), published)
    }

    private fun text(element: JsonElement): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun instant(stamp: String): Instant? = try {
        Instant.parse(stamp)
    } catch (_: DateTimeParseException) {
        null
    }

    companion object {
        const val REGISTRY = "https://registry.npmjs.org"
        private val json = Json { ignoreUnknownKeys = true }

        /** The production client of the npm registry: the family's outbound client (OkHttp, no redirects, no retries, bounded times). */
        fun connect(budget: RequestBudget): NpmRegistry = KtorNpmRegistry(KtorGitHub.httpClient(), budget)
    }
}

@Serializable
private data class PackumentDto(
    @SerialName("dist-tags") val distTags: Map<String, JsonElement> = emptyMap(),
    val time: Map<String, JsonElement> = emptyMap(),
)
