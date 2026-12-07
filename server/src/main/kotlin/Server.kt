package ch.nokillswit.anubis.server

import ch.nokillswit.anubis.store.History
import ch.nokillswit.anubis.store.PostgresHistory
import ch.nokillswit.anubis.store.StoreTimeouts
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import java.time.Duration

/** The report app as a server: [create] builds it, the caller starts it. */
object Server {
    /** Where the plain connector listens: this machine only. The https connector, which faces the host, comes with the TLS step. */
    const val LOOPBACK = "127.0.0.1"

    private const val CONNECT_SECONDS = 2L
    private const val STATEMENT_SECONDS = 5L
    private const val CALL_SECONDS = 10L

    /** The store's bounds for a request: a reader gives up on a dead store in seconds instead of holding the page. */
    val STORE_TIMEOUTS = StoreTimeouts(
        connect = Duration.ofSeconds(CONNECT_SECONDS),
        statement = Duration.ofSeconds(STATEMENT_SECONDS),
        call = Duration.ofSeconds(CALL_SECONDS),
    )

    /** The app over [history], not started: nothing listens until `start`. [signIn] is the real clock and randomness unless a test says. */
    fun create(
        config: AppConfig,
        history: History,
        signIn: SignIn = SignIn.of(config),
    ): EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration> =
        embeddedServer(Netty, port = config.httpPort, host = LOOPBACK) { app(history, signIn) }

    /** The store [config] points at, read as the SELECT-only role; nothing connects until the first read. */
    fun openHistory(config: AppConfig): History = PostgresHistory.connect(config.storeUrl, config.reportPassword, STORE_TIMEOUTS)
}
