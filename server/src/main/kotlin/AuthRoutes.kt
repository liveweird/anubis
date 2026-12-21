package ch.nokillswit.anubis.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.log
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import java.util.Objects

/** The one answer to any credentials or refresh token that is not accepted: it says nothing about which part was wrong. */
private const val NOT_ACCEPTED = "Unknown email or password"
private const val REFRESH_NOT_ACCEPTED = "Refresh token not accepted"
private const val LOCKED = "Too many failed sign-in attempts for this email - try again later"
private const val FULL = "Too many emails are being tracked - try again later"

/** The open sign-in routes: credentials for tokens, and a refresh token for a fresh pair. Each rides its per-address bucket. */
fun Route.signInRoutes(signIn: SignIn) {
    rateLimit(LOGIN_BUCKET) {
        post("/api/v1/login") {
            val request = call.receive<LoginRequest>()
            call.respond(signIn.login(call, request).toResponse())
        }
    }
    rateLimit(REFRESH_BUCKET) {
        post("/api/v1/refresh") {
            val request = call.receive<RefreshRequest>()
            call.respond(signIn.refresh(call, request).toResponse())
        }
    }
}

/** The bearer route that ends a session; it is mounted inside [protectedRoutes] with every other route that needs a sign-in. */
fun Route.signOutRoute(signIn: SignIn) {
    post("/api/v1/logout") {
        // The route is mounted inside the bearer provider, so a principal is always there. `requireNonNull` rather than a Kotlin
        // `?: error(...)`: that branch is unreachable, and the coverage floor takes no exclusion for it.
        val principal = Objects.requireNonNull<SessionPrincipal>(call.principal(), "logout needs the bearer provider")
        signIn.sessions.revoke(principal.sessionId)
        // Best effort by design: a body that is missing, does not parse or has no content type never fails the sign-out. A body over
        // the ceiling is no such case: a declared length over it is a 413 before this route runs (the session is left as it was), and
        // one that streams past it is a 413 from the receive below once the read passes the ceiling, after the session has ended. A
        // streamed body that fails to parse before the read gets that far is ignored like any unparseable body (a 204). A
        // cancellation is not caught either.
        val body = try {
            // Not nullable: a nullable receive answers null, and no exception, for a body the ceiling cut before the first read.
            call.receive<LogoutRequest>()
        } catch (e: BadRequestException) {
            e.rethrowTooLarge()
            null
        } catch (_: CannotTransformContentToTypeException) {
            null
        }
        body?.refreshToken?.let { signIn.sessions.revokeByRefresh(it) }
        call.application.log.info("sign-out: the session ended")
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun SignIn.login(call: ApplicationCall, request: LoginRequest): TokenPair {
    requireOpen(call, throttle.preflight(request.email))
    val credentials = account.check(request.email, request.password)
    if (credentials != Credentials.VALID) throw failed(call, request.email, credentials)
    requireOpen(call, throttle.recordSuccess(request.email))
    call.application.log.info("sign-in: ok")
    return sessions.open()
}

/** Counts the wrong attempt and says what the caller is told: the one `401`, or the refusal that got there first. */
private fun SignIn.failed(call: ApplicationCall, email: String, credentials: Credentials): SignInException {
    val log = call.application.log
    val failure = throttle.recordFailure(email)
    if (failure is Failure.Refused) return refuse(call, failure.refusal)
    if (failure is Failure.LockedNow) log.warn("sign-in: locked for {} s after {} failures in a row", failure.seconds, LOCKOUT_THRESHOLD)
    log.warn("sign-in: failed ({})", credentials.name.lowercase())
    return SignInException(HttpStatusCode.Unauthorized, NOT_ACCEPTED)
}

private fun requireOpen(call: ApplicationCall, refusal: Refusal?) {
    if (refusal != null) throw refuse(call, refusal)
}

private fun SignIn.refresh(call: ApplicationCall, request: RefreshRequest): TokenPair {
    val log = call.application.log
    return when (val refreshed = sessions.refresh(request.refreshToken)) {
        is Refreshed.Issued -> {
            if (refreshed.graceReplay) log.info("refresh: a retired token came back inside its grace, another pair issued")
            refreshed.pair
        }
        is Refreshed.Refused -> {
            // `replayed` also means the session has just ended.
            log.warn("refresh: not accepted ({})", refreshed.reason.name.lowercase())
            throw SignInException(HttpStatusCode.Unauthorized, REFRESH_NOT_ACCEPTED)
        }
    }
}

private fun refuse(call: ApplicationCall, refusal: Refusal): SignInException {
    call.application.log.warn("sign-in: refused ({})", refusal.reason.name.lowercase())
    val detail = if (refusal.reason == Refused.LOCKED) LOCKED else FULL
    return SignInException(HttpStatusCode.TooManyRequests, detail, refusal.retryAfterSeconds)
}
