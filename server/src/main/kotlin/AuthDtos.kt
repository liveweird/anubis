package ch.nokillswit.anubis.server

import kotlinx.serialization.Serializable

// The wire shapes of the sign-in routes: Hammurabi's `AuthDtos` without its userId, roles, disabledFeatures and language (the app has
// one account and no features). Every one that carries a password, a token or the account's email overrides `toString()` through
// `maskedSecret`: a default data-class rendering would print the value into any log line or stack trace that mentions the object.

@Serializable
data class LoginRequest(val email: String, val password: String) {
    // The email is the account's identity, and a caller may type a password into it: masked like the password.
    override fun toString(): String = "LoginRequest(email=${maskedSecret(email)}, password=${maskedSecret(password)})"
}

@Serializable
data class RefreshRequest(val refreshToken: String) {
    override fun toString(): String = "RefreshRequest(refreshToken=${maskedSecret(refreshToken)})"
}

@Serializable
data class LogoutRequest(val refreshToken: String? = null) {
    override fun toString(): String = "LogoutRequest(refreshToken=${maskedSecret(refreshToken)})"
}

/** A fresh pair: [token] is the access token; the expiries are Unix epoch milliseconds. */
@Serializable
data class LoginResponse(val token: String, val expiresAt: Long, val refreshToken: String, val refreshExpiresAt: Long) {
    override fun toString(): String =
        "LoginResponse(token=${maskedSecret(token)}, expiresAt=$expiresAt, refreshToken=${maskedSecret(refreshToken)}, " +
            "refreshExpiresAt=$refreshExpiresAt)"
}

internal fun TokenPair.toResponse() = LoginResponse(token, expiresAt, refreshToken, refreshExpiresAt)
