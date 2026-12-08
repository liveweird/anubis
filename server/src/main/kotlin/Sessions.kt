package ch.nokillswit.anubis.server

import org.slf4j.LoggerFactory
import java.security.SecureRandom
import java.util.Base64

/** How long an access token lives: 15 minutes. */
const val ACCESS_SECONDS = 900L

/** How long a refresh token lives: one hour, from the moment it is issued. */
const val REFRESH_SECONDS = 3600L

/** How long a session lives at most, whatever it does: 12 hours from the sign-in. Refreshing cannot extend a session past it. */
const val MAX_SESSION_SECONDS = 12L * 3600

/** How long after its retirement a refresh token may still be presented once more (a lost response, a second tab). */
const val REPLAY_GRACE_MILLIS = 60_000L

/** How many times one retired refresh token may get another pair inside its grace. */
const val MAX_GRACE_REUSES = 2

/** How many sessions are live at once: the oldest makes room for a new sign-in. */
const val MAX_SESSIONS = 20

/** How many retired refresh tokens are remembered at once: past it the oldest are forgotten (a replay of one is then just unknown). */
const val MAX_RETIRED = 10_000

private val log = LoggerFactory.getLogger(Sessions::class.java)

private const val TOKEN_BYTES = 32
private const val MILLIS_PER_SECOND = 1000L

/** The tokens one sign-in or refresh hands out, with their expiries as epoch milliseconds. */
data class TokenPair(val token: String, val expiresAt: Long, val refreshToken: String, val refreshExpiresAt: Long) {
    /** Without the tokens. */
    override fun toString(): String =
        "TokenPair(token=${maskedSecret(token)}, expiresAt=$expiresAt, refreshToken=${maskedSecret(refreshToken)}, " +
            "refreshExpiresAt=$refreshExpiresAt)"
}

/** Why a refresh token was not accepted. The caller is told neither: both answer one `401`. */
enum class RefreshRefusal {
    /** Never issued, expired, or of a session that has ended. */
    UNKNOWN,

    /** A retired token, presented after its grace: the whole session has just ended. */
    REPLAYED,
}

/** The outcome of presenting a refresh token. */
sealed interface Refreshed {
    /** A new pair; [graceReplay] says it answers a retired token presented inside its grace, not a current one. */
    data class Issued(val pair: TokenPair, val graceReplay: Boolean) : Refreshed

    data class Refused(val reason: RefreshRefusal) : Refreshed
}

/**
 * The sessions of the signed-in account: opaque tokens, held in memory (a restart signs everyone out). A token is 32 bytes of
 * [random], base64url; only its SHA-256 digest is kept, so what the process holds cannot be replayed from a heap dump or a log.
 *
 * A session has ONE current access token and ONE current refresh token. Refreshing RETIRES the presented refresh token and issues
 * a new pair (the old access token stops working). A retired token presented again within [REPLAY_GRACE_MILLIS] of its
 * retirement, at most [MAX_GRACE_REUSES] times, gets another pair (the donor's grace, `RefreshRotations`); presented after that, it
 * is a replay and ends the WHOLE session. At most [maxSessions] are live: signing in past that drops the oldest (and says so in the
 * log). A session ends [MAX_SESSION_SECONDS] after its sign-in at the latest: the expiries of every pair are capped to that instant.
 * A retired token is remembered until its own expiry, and at most [maxRetired] of them are (the oldest go first), so the memory is
 * bounded whatever the refresh rate.
 *
 * Thread-safe: every operation holds one lock, and none of them blocks.
 */
class Sessions(
    private val clock: () -> Long,
    private val random: SecureRandom,
    private val maxSessions: Int = MAX_SESSIONS,
    private val maxRetired: Int = MAX_RETIRED,
) {
    private class Session(val id: Long, val endsAt: Long) {
        var accessDigest = ""
        var accessExpiresAt = 0L
        var refreshDigest = ""
        var refreshExpiresAt = 0L
        var issuedAt = 0L
    }

    private class Retired(val session: Session, val retiredAt: Long, val expiresAt: Long) {
        var reuses = 0
    }

    private val live = mutableListOf<Session>()
    private val byAccess = HashMap<String, Session>()
    private val byRefresh = HashMap<String, Session>()
    // Insertion order is retirement order: the eldest entry is the first.
    private val retired = LinkedHashMap<String, Retired>()
    private var nextId = 1L
    private val lock = Any()

    /** Starts a session (the account has just been verified). */
    fun open(): TokenPair = synchronized(lock) {
        val now = clock()
        prune(now)
        if (live.size >= maxSessions) {
            log.warn("sign-in: {} sessions are live already, the one issued longest ago ended", maxSessions)
            drop(live.minBy { it.issuedAt })
        }
        val session = Session(nextId++, endsAt = now + MAX_SESSION_SECONDS * MILLIS_PER_SECOND)
        live += session
        issue(session, now)
    }

    /** The id of the session whose current access token is [token], while it lives; null for anything else. */
    fun authenticate(token: String): Long? = synchronized(lock) {
        byAccess[sha256Hex(token)]?.takeIf { it.accessExpiresAt > clock() }?.id
    }

    /** Presents [token] for a new pair; see the class comment for the rotation, the grace and the replay. */
    fun refresh(token: String): Refreshed = synchronized(lock) {
        val now = clock()
        prune(now)
        val digest = sha256Hex(token)
        val current = byRefresh[digest]
        if (current != null) {
            retire(current, now)
            return Refreshed.Issued(issue(current, now), graceReplay = false)
        }
        val old = retired[digest] ?: return Refreshed.Refused(RefreshRefusal.UNKNOWN)
        if (now - old.retiredAt < REPLAY_GRACE_MILLIS && old.reuses < MAX_GRACE_REUSES) {
            old.reuses++
            retire(old.session, now)
            return Refreshed.Issued(issue(old.session, now), graceReplay = true)
        }
        drop(old.session)
        Refreshed.Refused(RefreshRefusal.REPLAYED)
    }

    /** Ends the session [sessionId] (every token of it, retired ones included); a session that is gone is not an error. */
    fun revoke(sessionId: Long) = synchronized(lock) {
        live.firstOrNull { it.id == sessionId }?.let(::drop)
    }

    /** Ends the session that [refreshToken] is, or was, the refresh token of; an unknown token is not an error. */
    fun revokeByRefresh(refreshToken: String) = synchronized(lock) {
        val digest = sha256Hex(refreshToken)
        (byRefresh[digest] ?: retired[digest]?.session)?.let(::drop)
    }

    /** What is held (a test seam: what is revoked or expired must leave nothing behind). */
    internal fun held(): Held = synchronized(lock) { Held(live.size, retired.size) }

    /** Replaces the session's current pair with a fresh one issued at [now]. */
    private fun issue(session: Session, now: Long): TokenPair {
        val token = newToken(random)
        val refreshToken = newToken(random)
        byAccess.remove(session.accessDigest)
        byRefresh.remove(session.refreshDigest)
        session.accessDigest = sha256Hex(token)
        session.accessExpiresAt = minOf(now + ACCESS_SECONDS * MILLIS_PER_SECOND, session.endsAt)
        session.refreshDigest = sha256Hex(refreshToken)
        session.refreshExpiresAt = minOf(now + REFRESH_SECONDS * MILLIS_PER_SECOND, session.endsAt)
        session.issuedAt = now
        byAccess[session.accessDigest] = session
        byRefresh[session.refreshDigest] = session
        return TokenPair(token, session.accessExpiresAt, refreshToken, session.refreshExpiresAt)
    }

    /** Remembers the session's current refresh token as retired at [now], for as long as it would have lived. */
    private fun retire(session: Session, now: Long) {
        retired[session.refreshDigest] = Retired(session, now, session.refreshExpiresAt)
        while (retired.size > maxRetired) retired.remove(retired.keys.first())
    }

    private fun drop(session: Session) {
        live.remove(session)
        byAccess.remove(session.accessDigest)
        byRefresh.remove(session.refreshDigest)
        retired.values.removeIf { it.session === session }
    }

    private fun prune(now: Long) {
        live.filter { it.refreshExpiresAt <= now }.forEach(::drop)
        retired.values.removeIf { it.expiresAt <= now }
    }
}

/** How many sessions are live and how many retired refresh tokens are remembered. */
internal data class Held(val sessions: Int, val retired: Int)

private fun newToken(random: SecureRandom): String {
    val bytes = ByteArray(TOKEN_BYTES)
    random.nextBytes(bytes)
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}
