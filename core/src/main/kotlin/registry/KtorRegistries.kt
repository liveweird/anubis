package ch.nokillswit.anubis.registry

import ch.nokillswit.anubis.github.KtorGitHub
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** `maven-metadata.xml` is a few KiB even for a module with hundreds of versions; 2 MiB is a generous bound. */
private const val MAX_METADATA_BYTES = 2 * 1024 * 1024

/** A full packument carries every version's manifest (vite's is 39 MB); 64 MiB bounds it, counted after decoding. */
private const val MAX_PACKUMENT_BYTES = 64 * 1024 * 1024

private const val MAX_NAME_LENGTH = 214

private val GROUP = Regex("^[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*$")
private val ARTIFACT = Regex("^[A-Za-z0-9][A-Za-z0-9_.-]*$")
private val MAVEN_VERSION_SEGMENT = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")
private val NPM_NAME = Regex("^(@[A-Za-z0-9][A-Za-z0-9._-]*/)?[A-Za-z0-9][A-Za-z0-9._-]*$")
private val VERSIONS_BLOCK = Regex("<versions>(.*?)</versions>", RegexOption.DOT_MATCHES_ALL)
private val VERSION_TAG = Regex("<version>\\s*([^<\\s]+)\\s*</version>")

/** The length first: the grammar's regex recurses once per separator, so it only ever sees a name that fits the bound. */
private val MavenModule.isSafe: Boolean
    get() = group.length <= MAX_NAME_LENGTH && artifact.length <= MAX_NAME_LENGTH && GROUP.matches(group) && ARTIFACT.matches(artifact)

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
            it.boundedAnswer(maxMetadataBytes)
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
            it.boundedAnswer(maxPackumentBytes)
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
