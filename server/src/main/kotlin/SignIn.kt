package ch.nokillswit.anubis.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.CannotTransformContentToTypeException
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.response.header
import java.security.SecureRandom

/** The name of the bearer provider every protected route is behind. */
const val BEARER_AUTH = "bearer"

/** The realm of the bearer challenge. */
const val BEARER_REALM = "anubis"

/** The session a bearer call authenticated as. */
data class SessionPrincipal(val sessionId: Long)

/**
 * Everything the sign-in is made of: the one [account], the live [sessions] and the per-email [throttle]. [of] builds the real
 * thing from the configuration, with the system clock and a [SecureRandom]; tests build theirs with their own clock and random (and,
 * where they sign in many times in a minute, a bigger per-address allowance than [LOGIN_PER_MINUTE] and [REFRESH_PER_MINUTE]). The
 * per-minute figures are the address buckets' ([installRateLimits]); the readiness probe's rides along since it is the third.
 */
class SignIn(
    val account: Account,
    val sessions: Sessions,
    val throttle: LoginThrottle,
    val loginPerMinute: Int = LOGIN_PER_MINUTE,
    val refreshPerMinute: Int = REFRESH_PER_MINUTE,
    val readyPerMinute: Int = READY_PER_MINUTE,
) {
    companion object {
        fun of(
            config: AppConfig,
            clock: () -> Long = System::currentTimeMillis,
            random: SecureRandom = SecureRandom(),
        ): SignIn = SignIn(
            account = config.account,
            sessions = Sessions(clock, random),
            throttle = LoginThrottle(LOCKOUT_THRESHOLD, LOCKOUT_MILLIS, clock = clock),
        )
    }
}

/**
 * Installs what the sign-in needs: the bearer provider (the access token must be the current one of a live session) and the
 * per-address buckets ([installRateLimits]). An unauthenticated call is challenged with a `401`, which StatusPages dresses as a
 * problem (App.kt).
 */
fun Application.installSignIn(signIn: SignIn) {
    install(Authentication) {
        bearer(BEARER_AUTH) {
            realm = BEARER_REALM
            authenticate { credential -> signIn.sessions.authenticate(credential.token)?.let(::SessionPrincipal) }
        }
    }
    installRateLimits(signIn)
}

/**
 * The problem bodies of what the sign-in provokes, installed into StatusPages. A bearer call without a current access token (the
 * Authentication plugin's bodiless challenge) and the RateLimit plugin's bodiless rejection (it has set `Retry-After`) get the problem
 * body every other error carries. NOTE: the two status handlers intercept EVERY 401 and 429 StatusPages did not produce itself, so the
 * sign-in's own refusals are thrown as [SignInException], never answered directly, or their specific detail would be replaced. (The
 * challenge's `WWW-Authenticate: Bearer realm=anubis` survives the replacement.)
 */
internal fun StatusPagesConfig.signInProblems(rejections: RateLimitLog) {
    status(HttpStatusCode.Unauthorized) { call, status -> call.respondProblem(status, "Missing, invalid or expired access token") }
    status(HttpStatusCode.TooManyRequests) { call, status ->
        // Only the RateLimit plugin's own rejection gets here (a SignInException is a handled exception): say which bucket, coalesced.
        call.logRateLimited(rejections)
        call.respondProblem(status, "Rate limit exceeded - retry later")
    }
    exception<SignInException> { call, cause ->
        cause.retryAfterSeconds?.let { call.response.header(HttpHeaders.RetryAfter, it.toString()) }
        call.respondProblem(cause.status, cause.message)
    }
    // A body with no content type never reaches the JSON converter: that is a missing body (400); one with another content type is a
    // media type the operation does not take (415).
    exception<CannotTransformContentToTypeException> { call, _ ->
        if (call.request.headers[HttpHeaders.ContentType] == null) {
            call.respondProblem(HttpStatusCode.BadRequest, "Request body is missing or not JSON")
        } else {
            call.respondProblem(HttpStatusCode.UnsupportedMediaType, "Request body must use application/json")
        }
    }
}
