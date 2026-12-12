package ch.nokillswit.anubis.http

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

private const val KIB = 1024
private const val MIB = KIB * KIB

/**
 * The body as text, or null when it is longer than [max] bytes (counted after decoding: a gzip bomb is as large as it unpacks
 * to). At most `max + 1` bytes are ever read, so the caller must read the answer inside `HttpStatement.execute { }`: a saved
 * response (`client.get`) has the whole body in memory before this runs.
 */
internal suspend fun HttpResponse.boundedText(max: Int): String? {
    val bytes = bodyAsChannel().readBuffer(max.toLong() + 1).readByteArray()
    return if (bytes.size > max) null else bytes.decodeToString()
}

/**
 * The body as bytes, or null when it is longer than [max] bytes (an announced length over it is refused without reading a byte; a
 * body that outgrows its announcement stops at `max + 1`). The caller reads inside `HttpStatement.execute { }`, as for [boundedText].
 */
internal suspend fun HttpResponse.boundedBytes(max: Int): ByteArray? {
    if ((contentLength() ?: 0L) > max) return null
    val bytes = bodyAsChannel().readBuffer(max.toLong() + 1).readByteArray()
    return if (bytes.size > max) null else bytes
}

/** A bound for people: whole MiB as `16 MiB`, whole KiB as `64 KiB`, anything else in bytes. */
internal fun describeBound(bytes: Int): String = when {
    bytes % MIB == 0 -> "${bytes / MIB} MiB"
    bytes % KIB == 0 -> "${bytes / KIB} KiB"
    else -> "$bytes bytes"
}
