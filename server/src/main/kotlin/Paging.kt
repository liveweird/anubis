package ch.nokillswit.anubis.server

import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import kotlinx.serialization.Serializable

/** The page size of a list that does not say. */
const val DEFAULT_PAGE_SIZE = 20

/** The largest page (and the longest history) a caller may ask for: a bound on what one request makes the store read. */
const val MAX_PAGE_SIZE = 100

/**
 * A query parameter or path segment that is not what the operation takes. The message is fixed wording (never the input), and
 * StatusPages answers it as a 400 problem.
 */
class BadInput(override val message: String) : RuntimeException(message)

/** The `{ items, page, pageSize, total }` envelope of every list (Hammurabi's, ported). */
@Serializable
data class PageResponse<T>(val items: List<T>, val page: Int, val pageSize: Int, val total: Long)

/** A page of a list: [page] counts from 1. */
data class PageRequest(val page: Int, val pageSize: Int) {
    /** How many rows come before the page. */
    val offset: Long get() = (page - 1).toLong() * pageSize

    /** The envelope for what was read for this page. */
    fun <T> toPage(items: List<T>, total: Long): PageResponse<T> = PageResponse(items, page, pageSize, total)
}

/** `page` (from 1, default 1) and `pageSize` (1 to [MAX_PAGE_SIZE], default [DEFAULT_PAGE_SIZE]); anything else is a [BadInput]. */
fun ApplicationCall.parsePaging(): PageRequest {
    val params = request.queryParameters
    val page = params.singleValue("page")?.let { raw ->
        raw.toIntOrNull()?.takeIf { it >= 1 } ?: throw BadInput("page must be an integer of 1 or more")
    } ?: 1
    val pageSize = params.singleValue("pageSize")?.let { raw ->
        raw.toIntOrNull()?.takeIf { it in 1..MAX_PAGE_SIZE } ?: throw BadInput("pageSize must be an integer from 1 to $MAX_PAGE_SIZE")
    } ?: DEFAULT_PAGE_SIZE
    return PageRequest(page, pageSize)
}

/** `limit` (1 to [MAX_PAGE_SIZE]), or [default] when absent; anything else is a [BadInput]. */
fun ApplicationCall.parseLimit(default: Int): Int =
    request.queryParameters.singleValue("limit")?.let { raw ->
        raw.toIntOrNull()?.takeIf { it in 1..MAX_PAGE_SIZE } ?: throw BadInput("limit must be an integer from 1 to $MAX_PAGE_SIZE")
    } ?: default

/** The single value of [name], or null when absent; a repeated key is a [BadInput] (silently using the first would hide the other). */
internal fun Parameters.singleValue(name: String): String? {
    val all = getAll(name) ?: return null
    if (all.size > 1) throw BadInput("$name must not be repeated")
    return all.single()
}
