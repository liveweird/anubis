package ch.nokillswit.anubis.server

/** How many consecutive failures lock an email. */
const val LOCKOUT_THRESHOLD = 5

/** How long a lock lasts, and how long a failure counts: 15 minutes. */
const val LOCKOUT_MILLIS = 15L * 60 * 1000

/** How many distinct emails the throttle tracks at once; what is beyond it is refused until stale state expires. */
const val MAX_TRACKED_EMAILS = 10_000

/** Why a sign-in attempt is refused before its password is compared. */
enum class Refused { LOCKED, FULL }

/** A refusal and how long the caller should wait, in whole seconds. */
data class Refusal(val reason: Refused, val retryAfterSeconds: Long)

/** What one failed attempt did to its email's counter. */
sealed interface Failure {
    /** Counted; the email is not locked. */
    data object Recorded : Failure

    /** The failure that reached the threshold: the email is locked for [seconds]. */
    data class LockedNow(val seconds: Long) : Failure

    /** Not counted: the email is locked already (another request got there first) or the throttle is full. */
    data class Refused(val refusal: Refusal) : Failure
}

/**
 * The per-email sign-in throttle (Hammurabi's `LoginThrottle`, without its MFA escalation): after [threshold] consecutive failures
 * for the same submitted email, further attempts are refused for [lockoutMillis], WHETHER OR NOT the email is the account's (so a
 * refusal says nothing about existence), and independent of the per-address rate limit, which rotating hosts sidestep. A failure
 * counts for [lockoutMillis] after the last one. A sign-in clears the counter.
 *
 * In memory, one instance: a restart only resets it, never grants access. The key is a SHA-256 of the canonical email, so a long
 * submission is never retained. At most [maxTracked] emails are held: a NEW one is refused ([Refused.FULL]) until stale state
 * expires, while a tracked one carries on, so junk emails cannot buy free guesses at a tracked one.
 */
open class LoginThrottle(
    private val threshold: Int,
    private val lockoutMillis: Long,
    private val maxTracked: Int = MAX_TRACKED_EMAILS,
    private val clock: () -> Long,
) {
    private class State(val failures: Int, val lockedUntil: Long, val expiresAt: Long)

    private val states = HashMap<String, State>()
    private val lock = Any()

    /**
     * BEFORE the password is compared: a refusal, or null to go on. Open for one reason: a test skips it to reach the rechecks below,
     * which only a request that races another past this point can reach.
     */
    open fun preflight(email: String): Refusal? = synchronized(lock) {
        val now = clock()
        prune(now)
        refusalFor(states[key(email)], now)
    }

    /** Counts one wrong attempt, rechecking the refusals atomically (a request may have passed [preflight] just before a lock). */
    fun recordFailure(email: String): Failure = synchronized(lock) {
        val now = clock()
        prune(now)
        val key = key(email)
        val current = states[key]
        val refusal = refusalFor(current, now)
        if (refusal != null) return Failure.Refused(refusal)
        val failures = (current?.failures ?: 0) + 1
        if (failures >= threshold) {
            states[key] = State(0, now + lockoutMillis, now + lockoutMillis)
            Failure.LockedNow(lockoutMillis / MILLIS_PER_SECOND)
        } else {
            states[key] = State(failures, 0, now + lockoutMillis)
            Failure.Recorded
        }
    }

    /** A verified sign-in clears the counter, unless a lock tripped since [preflight]: then it is that refusal. */
    fun recordSuccess(email: String): Refusal? = synchronized(lock) {
        val now = clock()
        prune(now)
        val key = key(email)
        refusalFor(states[key], now) ?: run {
            states.remove(key)
            null
        }
    }

    private fun refusalFor(state: State?, now: Long): Refusal? = when {
        state != null && state.lockedUntil > now -> Refusal(Refused.LOCKED, secondsUntil(state.lockedUntil, now))
        state == null && states.size >= maxTracked -> Refusal(Refused.FULL, lockoutMillis / MILLIS_PER_SECOND)
        else -> null
    }

    private fun prune(now: Long) {
        states.values.removeIf { it.expiresAt <= now }
    }

    private fun key(email: String): String = sha256Hex(canonicalEmail(email))

    private fun secondsUntil(instant: Long, now: Long): Long = (instant - now + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND

    private companion object {
        const val MILLIS_PER_SECOND = 1000L
    }
}
