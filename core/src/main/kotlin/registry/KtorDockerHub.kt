package ch.nokillswit.anubis.registry

import ch.nokillswit.anubis.github.KtorGitHub
import io.ktor.client.HttpClient
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException

private const val KIB = 1024

/** The token answer is a JWT and a few numbers; 64 KiB is generous. */
private const val MAX_TOKEN_BYTES = 64 * KIB

/** The whole tag list of the largest official image (node: 9,433 names) is 157 KB; 4 MiB bounds it, counted after decoding. */
private const val MAX_LIST_BYTES = 4 * KIB * KIB

/** One tag's answer is 1.4 to 5.5 KB with its images; 256 KiB bounds it. */
private const val MAX_TAG_BYTES = 256 * KIB

private const val MAX_NAME_LENGTH = 255
private const val MAX_TOKEN_LENGTH = 16 * KIB

/** A namespace or repository name of Docker Hub: lowercase letters and digits, separated by `.`, `_`, `__` or dashes. */
private val HUB_NAME = Regex("^[a-z0-9]+(?:(?:[._]|__|-+)[a-z0-9]+)*$")

/** A tag: the distribution spec's grammar, 128 characters at most. */
private val HUB_TAG = Regex("^[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}$")

/** The characters of a JWT (base64url and dots) and of base64: nothing that could end a header line. */
private val TOKEN_CHARS = Regex("^[A-Za-z0-9._~+/=-]+$")

/** The statuses of a list that mean "no such public repository": Hub answers 401 for a repository that does not exist. */
private val NO_SUCH_REPOSITORY = setOf(HttpStatusCode.Unauthorized, HttpStatusCode.Forbidden, HttpStatusCode.NotFound)

/** The length first: the grammar's regex recurses once per separator, so it only ever sees a name that fits the bound. */
private val HubImage.isSafe: Boolean
    get() = namespace.length <= MAX_NAME_LENGTH && name.length <= MAX_NAME_LENGTH && HUB_NAME.matches(namespace) && HUB_NAME.matches(name)

/** The three hosts of Docker Hub, as base URLs: the registry (tag names), its token service, and the site (a tag's last push). */
internal data class DockerHubHosts(val registry: String, val auth: String, val hub: String)

/** How long each of the three answers may be, in bytes counted after decoding. */
internal data class DockerHubBounds(val token: Int, val list: Int, val tag: Int)

/**
 * [ImageRegistry] over Docker Hub's three public hosts, all fixed ([DockerHubHosts]): `registry-1.docker.io` lists a repository's
 * tag names in one answer once it is given an anonymous bearer token from `auth.docker.io`; `hub.docker.com` answers one tag with
 * the time it was last pushed (the registry gives no date without reading a manifest, which spends the pull allowance). No URL is
 * built from anything but a namespace, a name and a tag that passed their grammar: not from the token service's realm, a `Link`
 * or a `Location`. The token is asked per list, kept in memory for that one request, sent to the registry host only, never put in
 * a message, and its characters are checked before it enters a header. The list is asked whole: an answer that says there is a
 * next page is not complete, and the caller treats the image as one it cannot place. Each question is asked once, the answer or
 * the failure is remembered, and requests go one at a time.
 */
class KtorDockerHub internal constructor(
    client: HttpClient,
    budget: RequestBudget,
    hosts: DockerHubHosts = DockerHubHosts(REGISTRY, AUTH, HUB),
    private val bounds: DockerHubBounds = DockerHubBounds(MAX_TOKEN_BYTES, MAX_LIST_BYTES, MAX_TAG_BYTES),
) : ImageRegistry {
    private val registry = RegistryCall(client, budget, hosts.registry)
    private val auth = RegistryCall(client, budget, hosts.auth)
    private val hub = RegistryCall(client, budget, hosts.hub)
    private val listed = Memo<TagList?>()
    private val pushed = Memo<Instant?>()

    @Synchronized
    override fun tags(image: HubImage): TagList? = if (image.isSafe) listed.of("$image") { fetchTags(image) } else null

    @Synchronized
    override fun pushedAt(image: HubImage, tag: String): Instant? =
        if (image.isSafe && HUB_TAG.matches(tag)) pushed.of("$image:$tag") { fetchPushedAt(image, tag) } else null

    private fun fetchTags(image: HubImage): TagList? {
        val token = fetchToken(image)
        return registry.request(
            "/v2/$image/tags/list",
            head = false,
            accept = "application/json",
            access = Access(token, NO_SUCH_REPOSITORY),
        ) { response ->
            val more = response.headers[HttpHeaders.Link] != null
            val dto = decode(TagsDto.serializer(), response.boundedAnswer(bounds.list)) { "something that is not a tag list for $image" }
            TagList(dto.tags.orEmpty(), complete = !more)
        }
    }

    /** An anonymous pull token for [image]; a failure to get one is a [RegistryException]: the list cannot be asked without it. */
    private fun fetchToken(image: HubImage): String {
        val dto = auth.request("/token?service=$SERVICE&scope=repository:$image:pull", head = false, accept = "application/json") {
            decode(TokenDto.serializer(), it.boundedAnswer(bounds.token)) { "something that is not a token" }
        }
        val token = dto?.token
        if (token == null || token.length > MAX_TOKEN_LENGTH || !TOKEN_CHARS.matches(token)) {
            throw RegistryException("$AUTH_HOST sent no usable token")
        }
        return token
    }

    private fun fetchPushedAt(image: HubImage, tag: String): Instant? =
        hub.request("/v2/namespaces/${image.namespace}/repositories/${image.name}/tags/$tag", head = false, accept = "application/json") {
            val dto = decode(HubTagDto.serializer(), it.boundedAnswer(bounds.tag)) { "something that is not a tag of $image" }
            listOf(dto.pushed, dto.updated).firstNotNullOfOrNull { stamp -> stamp?.let(::instant) }
                ?: throw RegistryException("Docker Hub sent no usable push time for $image:$tag")
        }

    private fun <T> decode(serializer: KSerializer<T>, body: String, what: () -> String): T = try {
        json.decodeFromString(serializer, body)
    } catch (e: SerializationException) {
        throw RegistryException("Docker Hub sent ${what()}", e)
    }

    private fun instant(stamp: String): Instant? = try {
        OffsetDateTime.parse(stamp).toInstant()
    } catch (_: DateTimeParseException) {
        null
    }

    companion object {
        const val REGISTRY = "https://registry-1.docker.io"
        const val AUTH = "https://auth.docker.io"
        const val HUB = "https://hub.docker.com"

        /** What a run of the check may send to Docker Hub in all: its own budget, so it never spends the released checks'. */
        const val MAX_REQUESTS = 300

        private const val SERVICE = "registry.docker.io"
        private const val AUTH_HOST = "auth.docker.io"
        private val json = Json { ignoreUnknownKeys = true }

        /** The production client of Docker Hub: the family's outbound client (OkHttp, no redirects, no retries, bounded times). */
        fun connect(budget: RequestBudget): ImageRegistry = KtorDockerHub(httpClient(), budget)

        /** The family's one outbound client, shared with GitHub's: it follows no redirect, so the bearer never leaves the registry host. */
        internal fun httpClient(): HttpClient = KtorGitHub.httpClient()
    }
}

@Serializable
private data class TokenDto(val token: String? = null)

@Serializable
private data class TagsDto(val tags: List<String>? = null)

@Serializable
private data class HubTagDto(
    @SerialName("tag_last_pushed") val pushed: String? = null,
    @SerialName("last_updated") val updated: String? = null,
)
