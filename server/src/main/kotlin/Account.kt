package ch.nokillswit.anubis.server

import java.security.MessageDigest

/** An email as the sign-in compares and throttles it: padding and case do not tell two submissions apart. */
internal fun canonicalEmail(email: String): String = email.trim().lowercase()

/** What a submitted email and password turned out to be. Told apart for the log only: the caller gets one answer for both failures. */
enum class Credentials { VALID, WRONG_PASSWORD, UNKNOWN_EMAIL }

/**
 * The one account the app signs in (`ANUBIS_APP_EMAIL` and `ANUBIS_APP_PASSWORD`, the committed local values of
 * `ops/app/compose.yaml` unless the deployment sets its own). Only SHA-256 digests of the two are kept, and a submission is
 * compared by digest in constant time ([MessageDigest.isEqual]): the work is the same whatever the submission, the email's and the
 * password's comparisons both always run, and the result is decided only after both. There is no password hash to slow a guess
 * down: the password is a fixed local value and the app is published on this machine's loopback only, which is the boundary;
 * guessing is bounded by the lockout and the rate limits.
 */
class Account private constructor(private val emailDigest: ByteArray, private val passwordDigest: ByteArray) {
    /** Judges one submission; it never throws and never short-circuits between the two comparisons. */
    fun check(email: String, password: String): Credentials {
        val emailMatches = MessageDigest.isEqual(sha256(canonicalEmail(email)), emailDigest)
        val passwordMatches = MessageDigest.isEqual(sha256(password), passwordDigest)
        return when {
            !emailMatches -> Credentials.UNKNOWN_EMAIL
            !passwordMatches -> Credentials.WRONG_PASSWORD
            else -> Credentials.VALID
        }
    }

    /** Without the digests. */
    override fun toString(): String = "Account(***)"

    companion object {
        fun of(email: String, password: String): Account = Account(sha256(canonicalEmail(email)), sha256(password))
    }
}
