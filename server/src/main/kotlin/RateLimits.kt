package ch.nokillswit.anubis.server

import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.RateLimitConfig
import io.ktor.util.AttributeKey
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.seconds

/** `POST /api/v1/login` per client address and minute: a person types a password a few times; the rest is a script. */
const val LOGIN_PER_MINUTE = 10

/** `POST /api/v1/refresh` per client address and minute: the app renews every 15 minutes, a few tabs at most. */
const val REFRESH_PER_MINUTE = 30

/**
 * `GET /api/v1/ready` per client address and minute (Hammurabi's figure): the container's probe asks every few seconds (12 to 30 a
 * minute), while one caller can no longer hold the store's connections with a flood of anonymous round trips.
 */
const val READY_PER_MINUTE = 60

private const val LOGIN = "login"
private const val REFRESH = "refresh"
private const val READY = "ready"

/** The name of the sign-in's rate-limit bucket. */
val LOGIN_BUCKET = RateLimitName(LOGIN)

/** The name of the refresh's rate-limit bucket. */
val REFRESH_BUCKET = RateLimitName(REFRESH)

/** The name of the readiness probe's rate-limit bucket. */
val READY_BUCKET = RateLimitName(READY)

/** The bucket a call last rode, stamped by the bucket's own `requestKey`; read when the plugin has rejected the call. */
private val BucketKey = AttributeKey<String>("RateLimitBucket")

/**
 * Installs the per-address buckets. The key is the TCP peer, never a header a caller can set (`X-Forwarded-For` is not read), so
 * rotating headers buys nothing; and behind a published container port every caller shares the one gateway address, which makes each
 * bucket ONE bucket for all of them (the spec says so). The RateLimit plugin gives its `429` no handle on the bucket, but it computes
 * the key right before rejecting, so the name stamped there is the rejecting bucket's.
 */
internal fun Application.installRateLimits(signIn: SignIn) {
    install(RateLimit) {
        bucket(LOGIN, signIn.loginPerMinute)
        bucket(REFRESH, signIn.refreshPerMinute)
        bucket(READY, signIn.readyPerMinute)
    }
}

private fun RateLimitConfig.bucket(name: String, limit: Int) {
    register(RateLimitName(name)) {
        rateLimiter(limit = limit, refillPeriod = 60.seconds)
        requestKey { call ->
            call.attributes.put(BucketKey, name)
            call.request.local.remoteAddress
        }
    }
}

/**
 * Says in the log that a bucket rejected a call, at most once per bucket per [RateLimitLog] window, with how many rejections the line
 * stands for. Never the address or the path: a flood must not write a line per request, nor attacker-chosen text.
 */
internal fun ApplicationCall.logRateLimited(rejections: RateLimitLog) {
    val bucket = attributes.getOrNull(BucketKey) ?: "unknown"
    rejections.admit(bucket)?.let { suppressed ->
        application.log.warn("rate limit: the {} bucket rejected a request ({} more since the last line)", bucket, suppressed)
    }
}

/**
 * Coalesces the rejection line (Hammurabi's `RateLimitAuditThrottle`): at most ONE line per bucket per [intervalMs]. [admit] returns
 * the number of rejections folded into the previous window when the caller should write a line now, or null when this rejection is
 * folded into the current one. The keys are the bucket names, a handful of fixed ones, so memory is bounded whoever floods.
 */
internal class RateLimitLog(
    private val intervalMs: Long = DEFAULT_INTERVAL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Window(var lastLineAt: Long, var suppressed: Long)

    private val windows = ConcurrentHashMap<String, Window>()

    fun admit(bucket: String): Long? {
        var emit: Long? = null
        windows.compute(bucket) { _, window ->
            val now = clock()
            when {
                window == null -> Window(now, 0).also { emit = 0 }
                now - window.lastLineAt >= intervalMs -> window.also {
                    emit = it.suppressed
                    it.lastLineAt = now
                    it.suppressed = 0
                }
                else -> window.also { it.suppressed++ }
            }
        }
        return emit
    }

    companion object {
        const val DEFAULT_INTERVAL_MS = 60_000L
    }
}
