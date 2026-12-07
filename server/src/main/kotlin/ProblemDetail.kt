package ch.nokillswit.anubis.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.path
import io.ktor.server.response.respond
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * An RFC 9457 problem detail, served as `application/problem+json`. `type` is `about:blank` (every problem of the API is told apart
 * by its status), so `title` is the status's reason phrase; `detail` is the occurrence-specific sentence and `instance` the request
 * path without its query (a query can carry text a log or a client should not see again).
 */
@Serializable
data class ProblemDetail(
    val type: String = "about:blank",
    val title: String,
    val status: Int,
    val detail: String? = null,
    val instance: String? = null,
)

/** The media type of an error body. */
val ProblemJson: ContentType = ContentType("application", "problem+json")

private val problemJson = Json { encodeDefaults = true; explicitNulls = false }

/**
 * Answers with a problem body. It goes through [TextContent] so that ContentNegotiation does not relabel it `application/json`, and
 * it is usable from anywhere, authentication challenges included, which run outside StatusPages.
 */
suspend fun ApplicationCall.respondProblem(status: HttpStatusCode, detail: String) {
    val problem = ProblemDetail(title = status.description, status = status.value, detail = detail, instance = request.path())
    respond(TextContent(problemJson.encodeToString(ProblemDetail.serializer(), problem), ProblemJson.withCharset(Charsets.UTF_8), status))
}
