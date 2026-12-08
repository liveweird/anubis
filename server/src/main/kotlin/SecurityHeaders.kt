package ch.nokillswit.anubis.server

import io.ktor.server.application.createApplicationPlugin

// A strict Content-Security-Policy for the web app and its JSON API (Hammurabi's, ported; they are served from one origin).
// - script-src 'self': the built bundle is external and hashed; index.html has no inline app scripts.
// - style-src 'unsafe-inline': REQUIRED by Mantine (its style props and CSS variables render inline `style` attributes and runtime
//   <style> tags). Styles only: script-src stays strict, so this does not reopen script injection.
// - img-src 'self' data:: local assets and data URIs.
// - connect-src 'self': the API is same-origin and the app opens no WebSocket.
// Pinned verbatim by SpaTest (the policy every page carries): an edit here is a deliberate test edit too.
internal const val APP_CSP =
    "default-src 'self'; " +
        "script-src 'self'; " +
        "style-src 'self' 'unsafe-inline'; " +
        "img-src 'self' data:; " +
        "font-src 'self'; " +
        "connect-src 'self'; " +
        "object-src 'none'; " +
        "base-uri 'self'; " +
        "form-action 'self'; " +
        "frame-ancestors 'none'"

/**
 * Defence in depth on every response (the code is XSS-safe by construction: React escapes, nothing renders raw HTML): the headers
 * contain the blast radius of a future regression and harden against clickjacking, MIME sniffing and referrer leakage.
 */
val SecurityHeaders = createApplicationPlugin("SecurityHeaders") {
    onCall { call ->
        val headers = call.response.headers
        headers.append("X-Content-Type-Options", "nosniff")
        headers.append("X-Frame-Options", "DENY")
        headers.append("Referrer-Policy", "no-referrer")
        headers.append("Permissions-Policy", "geolocation=(), camera=(), microphone=(), payment=()")
        headers.append("Content-Security-Policy", APP_CSP)
    }
}
