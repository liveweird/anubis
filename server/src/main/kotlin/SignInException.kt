package ch.nokillswit.anubis.server

import io.ktor.http.HttpStatusCode

/**
 * A sign-in answer that is not a success: [status] and [message] reach the caller (fixed sentences, never an input), and, for a
 * `429`, [retryAfterSeconds] as `Retry-After`. Thrown, not answered, because StatusPages replaces every directly answered `401` or
 * `429` with its own generic problem (App.kt); an exception it handles is left alone.
 */
class SignInException(val status: HttpStatusCode, override val message: String, val retryAfterSeconds: Long? = null) :
    RuntimeException(message)
