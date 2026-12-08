package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.StoreTimeouts
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.applicationEnvironment
import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import org.slf4j.LoggerFactory
import java.time.Duration

private val log = LoggerFactory.getLogger(Server::class.java)

/** The report app as a server: [create] builds it, the caller starts it. */
object Server {
    /** Where the plain connector always listens (the container's health check, with https on): this machine only; https's default. */
    const val LOOPBACK = "127.0.0.1"

    /** Said once at start when the account has the default password. */
    const val DEFAULT_PASSWORD_WARNING =
        "sign-in: the account has the default password; set ANUBIS_APP_PASSWORD before the app is reachable from anywhere but this machine"

    private const val CONNECT_SECONDS = 2L
    private const val STATEMENT_SECONDS = 5L
    private const val CALL_SECONDS = 10L

    /** The store's bounds for a request: a reader gives up on a dead store in seconds instead of holding the page. */
    val STORE_TIMEOUTS = StoreTimeouts(
        connect = Duration.ofSeconds(CONNECT_SECONDS),
        statement = Duration.ofSeconds(STATEMENT_SECONDS),
        call = Duration.ofSeconds(CALL_SECONDS),
    )

    /**
     * The app over [history], not started: nothing listens until `start`. [signIn] is the real clock and randomness unless a test says.
     * The plain connector is on [LOOPBACK]; with a keystore in [config] an https connector (TLS 1.2 and 1.3) joins it at
     * `config.tls.host`, and the plain one then serves the liveness probe alone ([PlainConnectorGuard]).
     * A keystore or web app directory that cannot be used is a [ConfigException], thrown here, before anything listens. An account
     * that still has the committed default password ([AppConfig.DEFAULT_APP_PASSWORD]) is said once, as a warning.
     */
    fun create(
        config: AppConfig,
        history: History,
        signIn: SignIn = SignIn.of(config),
    ): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> {
        config.webStaticDir?.let(Spa::require)
        if (config.account.check(config.email, AppConfig.DEFAULT_APP_PASSWORD) == Credentials.VALID) {
            log.warn(DEFAULT_PASSWORD_WARNING)
        }
        return embeddedServer(
            Netty,
            environment = applicationEnvironment {},
            configure = { connectors(config) },
            module = { app(history, signIn, webStaticDir = config.webStaticDir, httpsOnly = config.tls != null) },
        )
    }

    private fun NettyApplicationEngine.Configuration.connectors(config: AppConfig) {
        connector {
            port = config.httpPort
            host = LOOPBACK
        }
        config.tls?.let { tls ->
            val identity = Tls.load(tls)
            val password = { tls.keystorePassword.toCharArray() }
            sslConnector(identity.keyStore, identity.alias, password, password) {
                port = tls.port
                host = tls.host
                enabledProtocols = Tls.PROTOCOLS
            }
        }
    }

    /** The store [config] points at, read as the SELECT-only role; nothing connects until the first read. */
    fun openHistory(config: AppConfig): History = PostgresHistory.connect(config.storeUrl, config.reportPassword, STORE_TIMEOUTS)
}
