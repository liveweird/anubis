package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.StoreUrl
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** A refused configuration. Its message names the variables (or, for the keystore, its file) at fault, never a secret. */
class ConfigException(message: String) : IllegalArgumentException(message)

/**
 * The TLS connector's settings: the PKCS#12 [keystore] and its [keystorePassword], and where it listens ([host], an IPv4 address;
 * this machine only unless the deployment says otherwise).
 */
data class TlsConfig(val port: Int, val keystore: Path, val keystorePassword: String, val host: String = Server.LOOPBACK) {
    /** Without the password. */
    override fun toString(): String = "TlsConfig(host=$host, port=$port, keystore=$keystore, keystorePassword=***)"
}

/**
 * What the report app runs with, typed and read once from the environment ([fromEnv]); nothing else reads the environment.
 *
 * - `ANUBIS_STORE_URL`: the store's address on the compose network (`jdbc:postgresql://HOST:PORT/DATABASE`).
 * - `ANUBIS_REPORT_PASSWORD_FILE`: the path of a file holding the password of the SELECT-only store role.
 * - `ANUBIS_APP_EMAIL`: the one account that may sign in; `ANUBIS_APP_PASSWORD_FILE`: the path of the file holding its password, at
 *   least [MIN_APP_PASSWORD_CHARS] characters. Both passwords come by FILE (a 0600 file mounted read-only), never as an environment
 *   value (`docker inspect` and `/proc` show an environment). A file is read once, here; its trailing newlines and carriage returns
 *   (the whole run, as `scripts/app.sh` strips it before it gives the role the same password) are not part of the password. A file
 *   that is missing, unreadable or empty is refused, naming the variable only.
 * - `ANUBIS_APP_HTTP_PORT` (default 8080): the plain connector, bound to 127.0.0.1 only.
 * - `ANUBIS_APP_TLS_KEYSTORE`, `ANUBIS_APP_TLS_KEYSTORE_PASSWORD`, `ANUBIS_APP_TLS_PORT` (default 8443): the https connector; no
 *   keystore, no https.
 * - `ANUBIS_APP_TLS_HOST` (default 127.0.0.1, an IPv4 address): where the https connector binds. Inside the container the compose
 *   file sets 0.0.0.0 (the published port reaches the container's own interface) and publishes it on the host's loopback only; a
 *   run outside a container stays on this machine unless told otherwise.
 * - `WEB_STATIC_DIR` (optional): the built web app to serve.
 */
data class AppConfig(
    val storeUrl: StoreUrl,
    val reportPassword: String,
    val email: String,
    val account: Account,
    val httpPort: Int,
    val tls: TlsConfig?,
    val webStaticDir: Path?,
) {
    /** Without the passwords: a configuration reaches a log line or a stack trace now and then. */
    override fun toString(): String =
        "AppConfig(storeUrl=$storeUrl, reportPassword=***, email=$email, account=$account, httpPort=$httpPort, tls=$tls, " +
            "webStaticDir=$webStaticDir)"

    companion object {
        const val STORE_URL = "ANUBIS_STORE_URL"
        const val REPORT_PASSWORD_FILE = "ANUBIS_REPORT_PASSWORD_FILE"
        const val EMAIL = "ANUBIS_APP_EMAIL"
        const val PASSWORD_FILE = "ANUBIS_APP_PASSWORD_FILE"
        const val HTTP_PORT = "ANUBIS_APP_HTTP_PORT"
        const val TLS_PORT = "ANUBIS_APP_TLS_PORT"
        const val TLS_HOST = "ANUBIS_APP_TLS_HOST"
        const val TLS_KEYSTORE = "ANUBIS_APP_TLS_KEYSTORE"
        const val TLS_KEYSTORE_PASSWORD = "ANUBIS_APP_TLS_KEYSTORE_PASSWORD"
        const val WEB_STATIC_DIR = "WEB_STATIC_DIR"

        /** The shortest app password accepted: only a lockout and rate limits guard the account, so it must be a long random one. */
        const val MIN_APP_PASSWORD_CHARS = 24

        private const val DEFAULT_HTTP_PORT = 8080
        private const val DEFAULT_TLS_PORT = 8443

        /**
         * The configuration [env] describes. Every problem is collected before the refusal, so one run names every missing or invalid
         * variable; a value (or a password file's path or content) is never part of the message. (The keystore's own refusals, from
         * [Tls.load] when the server is built, do name the keystore's file: a path is no secret, the password is never named.) The
         * app password is digested into the [Account]; only the digest is kept.
         */
        fun fromEnv(env: Map<String, String>): AppConfig {
            val reader = EnvReader(env)
            val storeUrl = reader.storeUrl()
            val reportPassword = reader.secretFile(REPORT_PASSWORD_FILE)
            val email = reader.required(EMAIL)
            val password = reader.secretFile(PASSWORD_FILE, MIN_APP_PASSWORD_CHARS)
            val httpPort = reader.port(HTTP_PORT, DEFAULT_HTTP_PORT)
            val tlsPort = reader.port(TLS_PORT, DEFAULT_TLS_PORT)
            val tlsHost = reader.address(TLS_HOST, Server.LOOPBACK)
            val keystore = reader.text(TLS_KEYSTORE)
            val keystorePassword = if (keystore == null) "" else reader.required(TLS_KEYSTORE_PASSWORD)
            reader.refuseIfProblems()
            return AppConfig(
                storeUrl = storeUrl,
                reportPassword = reportPassword,
                email = email,
                account = Account.of(email, password),
                httpPort = httpPort,
                tls = keystore?.let { TlsConfig(tlsPort, Path.of(it), keystorePassword, tlsHost) },
                webStaticDir = reader.text(WEB_STATIC_DIR)?.let { Path.of(it) },
            )
        }
    }
}

/** Reads the environment and remembers what is wrong with it (by variable name only) until [refuseIfProblems]. */
private class EnvReader(private val env: Map<String, String>) {
    private val problems = mutableListOf<String>()

    /** The trimmed value of [name], or null when it is unset or blank. */
    fun text(name: String): String? {
        val value = env[name]?.trim()
        return if (value.isNullOrEmpty()) null else value
    }

    /** A missing value reads as "": the problem is recorded and [refuseIfProblems] keeps the placeholder from ever escaping. */
    fun required(name: String): String = text(name) ?: "".also { problems += "missing $name" }

    /**
     * The content of the file [name] points at, without its trailing newlines and carriage returns; "" (with the problem recorded)
     * when the variable is unset, or the file is unreadable or empty, or shorter than [minChars]. Neither the path nor the content
     * reaches a problem.
     */
    fun secretFile(name: String, minChars: Int = 1): String {
        val path = text(name)
        val content = path?.let(::readTrimmed)
        when {
            path == null -> problems += "missing $name"
            content == null -> problems += "unreadable $name"
            content.isEmpty() -> problems += "empty $name"
            content.codePointCount(0, content.length) < minChars -> problems += "invalid $name (at least $minChars characters)"
        }
        return content ?: ""
    }

    /**
     * The file's text without ANY trailing newline or carriage return, or null when it cannot be read as text. `scripts/app.sh`
     * (`read_secret`) strips the same run from the same file, so the store role and the app hold the same password.
     */
    private fun readTrimmed(path: String): String? = try {
        Files.readString(Path.of(path)).trimEnd('\n', '\r')
    } catch (_: IOException) {
        null
    } catch (_: InvalidPathException) {
        null
    }

    fun port(name: String, default: Int): Int {
        val raw = text(name) ?: return default
        val port = raw.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
        if (port == null) problems += "invalid $name (a port from 1 to $MAX_PORT)"
        return port ?: default
    }

    /** An IPv4 address (four decimal octets), not a name: binding must not wait on a resolver. */
    fun address(name: String, default: String): String {
        val raw = text(name) ?: return default
        val octets = raw.split('.')
        val valid = octets.size == IPV4_OCTETS &&
            octets.all { it.length in 1..MAX_OCTET_DIGITS && it.all(Char::isDigit) && it.toInt() <= MAX_OCTET }
        if (!valid) problems += "invalid $name (an IPv4 address)"
        return if (valid) raw else default
    }

    fun storeUrl(): StoreUrl {
        val raw = required(AppConfig.STORE_URL)
        if (raw.isEmpty()) return StoreUrl.DEFAULT
        return runCatching { StoreUrl.onComposeNetwork(raw) }.getOrElse {
            problems += "invalid ${AppConfig.STORE_URL}"
            StoreUrl.DEFAULT
        }
    }

    fun refuseIfProblems() {
        if (problems.isNotEmpty()) throw ConfigException("invalid configuration: " + problems.joinToString("; "))
    }

    private companion object {
        const val MAX_PORT = 65_535
        const val IPV4_OCTETS = 4
        const val MAX_OCTET = 255
        const val MAX_OCTET_DIGITS = 3
    }
}
