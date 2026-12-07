package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.StoreUrl
import java.nio.file.Path

/** A refused configuration. Its message names the variables at fault, never a value. */
class ConfigException(message: String) : IllegalArgumentException(message)

/** The TLS connector's settings: the PKCS#12 [keystore] and its [keystorePassword]. */
data class TlsConfig(val port: Int, val keystore: Path, val keystorePassword: String) {
    /** Without the password. */
    override fun toString(): String = "TlsConfig(port=$port, keystore=$keystore, keystorePassword=***)"
}

/**
 * What the report app runs with, typed and read once from the environment ([fromEnv]); nothing else reads the environment.
 *
 * - `ANUBIS_STORE_URL`: the store's address on the compose network (`jdbc:postgresql://HOST:PORT/DATABASE`).
 * - `ANUBIS_REPORT_PASSWORD`: the password of the SELECT-only store role.
 * - `ANUBIS_APP_EMAIL`, `ANUBIS_APP_PASSWORD`: the one account that may sign in.
 * - `ANUBIS_APP_HTTP_PORT` (default 8080): the plain connector, bound to 127.0.0.1 only.
 * - `ANUBIS_APP_TLS_KEYSTORE`, `ANUBIS_APP_TLS_KEYSTORE_PASSWORD`, `ANUBIS_APP_TLS_PORT` (default 8443): the https connector; no
 *   keystore, no https.
 * - `WEB_STATIC_DIR` (optional): the built web app to serve.
 */
data class AppConfig(
    val storeUrl: StoreUrl,
    val reportPassword: String,
    val email: String,
    val password: String,
    val httpPort: Int,
    val tls: TlsConfig?,
    val webStaticDir: Path?,
) {
    /** Without the passwords: a configuration reaches a log line or a stack trace now and then. */
    override fun toString(): String =
        "AppConfig(storeUrl=$storeUrl, reportPassword=***, email=$email, password=***, httpPort=$httpPort, tls=$tls, " +
            "webStaticDir=$webStaticDir)"

    companion object {
        const val STORE_URL = "ANUBIS_STORE_URL"
        const val REPORT_PASSWORD = "ANUBIS_REPORT_PASSWORD"
        const val EMAIL = "ANUBIS_APP_EMAIL"
        const val PASSWORD = "ANUBIS_APP_PASSWORD"
        const val HTTP_PORT = "ANUBIS_APP_HTTP_PORT"
        const val TLS_PORT = "ANUBIS_APP_TLS_PORT"
        const val TLS_KEYSTORE = "ANUBIS_APP_TLS_KEYSTORE"
        const val TLS_KEYSTORE_PASSWORD = "ANUBIS_APP_TLS_KEYSTORE_PASSWORD"
        const val WEB_STATIC_DIR = "WEB_STATIC_DIR"

        private const val DEFAULT_HTTP_PORT = 8080
        private const val DEFAULT_TLS_PORT = 8443

        /**
         * The configuration [env] describes. Every problem is collected before the refusal, so one run names every missing or invalid
         * variable; a value is never part of the message.
         */
        fun fromEnv(env: Map<String, String>): AppConfig {
            val reader = EnvReader(env)
            val storeUrl = reader.storeUrl()
            val reportPassword = reader.required(REPORT_PASSWORD)
            val email = reader.required(EMAIL)
            val password = reader.required(PASSWORD)
            val httpPort = reader.port(HTTP_PORT, DEFAULT_HTTP_PORT)
            val tlsPort = reader.port(TLS_PORT, DEFAULT_TLS_PORT)
            val keystore = reader.text(TLS_KEYSTORE)
            val keystorePassword = if (keystore == null) "" else reader.required(TLS_KEYSTORE_PASSWORD)
            reader.refuseIfProblems()
            return AppConfig(
                storeUrl = storeUrl,
                reportPassword = reportPassword,
                email = email,
                password = password,
                httpPort = httpPort,
                tls = keystore?.let { TlsConfig(tlsPort, Path.of(it), keystorePassword) },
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

    fun port(name: String, default: Int): Int {
        val raw = text(name) ?: return default
        val port = raw.toIntOrNull()?.takeIf { it in 1..MAX_PORT }
        if (port == null) problems += "invalid $name (a port from 1 to $MAX_PORT)"
        return port ?: default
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
    }
}
