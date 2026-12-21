package ch.nokillswit.anubis.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.PayloadTooLargeException

/**
 * The body limit's exception when it is why the body did not decode. A streamed body that passes the ceiling fails the read with a
 * [PayloadTooLargeException], but when it does so before the decoder first looks, Ktor finds a closed channel and reports a body that
 * is not there, with the limit's exception as the cause only: about one oversized stream in a hundred.
 */
internal fun BadRequestException.tooLarge(): PayloadTooLargeException? =
    generateSequence(cause) { it.cause }.filterIsInstance<PayloadTooLargeException>().firstOrNull()

/** Throws the body limit's exception when it is why the body did not decode, for a route that forgives any other unreadable body. */
internal fun BadRequestException.rethrowTooLarge() {
    tooLarge()?.let { throw it }
}

/** The answer to a body over the ceiling ([MAX_REQUEST_BODY_BYTES]). */
internal suspend fun ApplicationCall.respondTooLarge() =
    respondProblem(HttpStatusCode.PayloadTooLarge, "Request body exceeds the size limit")
