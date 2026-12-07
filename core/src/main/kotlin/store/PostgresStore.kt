package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.engine.daemonThreads
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.oneLine
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.postgresql.PostgresqlConnectionFactoryProvider
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactoryOptions
import kotlinx.coroutines.runBlocking
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The bounds on every store call (`.claude/docs/persistence.md` "Bounds"): [connect] caps reaching the server (the TCP connect, the
 * login, a pooled connection), [statement] caps one statement (the server cancels it), and [call] caps the whole call, because the
 * R2DBC driver has no read time-out of its own and a server that stops answering would otherwise hold the run forever.
 */
data class StoreTimeouts(val connect: Duration, val statement: Duration, val call: Duration) {
    init {
        // pgjdbc and the server count whole seconds, and a zero there means "wait forever".
        require(listOf(connect, statement).all { it >= ONE_SECOND } && !call.isNegative && !call.isZero) {
            "the store's connect and statement time-outs are at least 1 s, and its call time-out is positive"
        }
    }

    companion object {
        private val ONE_SECOND: Duration = Duration.ofSeconds(1)
        val DEFAULT = StoreTimeouts(connect = Duration.ofSeconds(5), statement = Duration.ofSeconds(30), call = Duration.ofSeconds(60))
    }
}

/**
 * The [Store] on the Postgres of `scripts/store.sh` (DESIGN.md §10.2, M3-1): Exposed on R2DBC for the reads and writes, Flyway on
 * one short JDBC connection for the schema. Nothing connects at construction; the first call migrates the schema, then each call
 * opens a pool of two connections for itself and disposes it when it ends (a batch job makes one or two calls). The calls are
 * synchronous: the coroutine runs under `runBlocking` on a worker thread, and the caller waits for it at most [StoreTimeouts.call].
 * Every failure, a time-out included, is a [StoreException] that names the store's URL and never carries the password.
 */
class PostgresStore private constructor(
    private val url: StoreUrl,
    private val password: String,
    private val timeouts: StoreTimeouts,
) : Store {
    private val workers = Executors.newCachedThreadPool(daemonThreads("anubis-store"))

    // Once per store, on the first call's thread (so inside its time-out); a failure is not remembered: the next call tries again.
    private val options: ConnectionFactoryOptions by lazy {
        migrate()
        r2dbcOptions()
    }

    override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> =
        if (keys.isEmpty()) emptyMap() else call("read the baselines", "") { readBaselines(keys) }

    override fun record(run: Run, kind: RunKind): Recorded = call("keep the run", " (it may have been kept)") { keepRun(run, kind) }

    private fun <T> call(what: String, ifTimedOut: String, block: suspend R2dbcTransaction.() -> T): T {
        val answer = workers.submit<T> { pooled { database -> runBlocking { suspendTransaction(database) { block() } } } }
        return try {
            answer.get(timeouts.call.toMillis(), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            answer.cancel(true)
            throw StoreException("the store at $url did not $what within ${timeouts.call.toMillis()} ms$ifTimedOut", e)
        } catch (e: ExecutionException) {
            throw StoreException("the store at $url could not $what: ${innermost(e).oneLine()}", e)
        }
    }

    private fun <T> pooled(use: (R2dbcDatabase) -> T): T {
        val pool = ConnectionPool(
            ConnectionPoolConfiguration.builder(ConnectionFactories.get(options))
                .maxSize(POOL_SIZE)
                .initialSize(1)
                .maxAcquireTime(timeouts.connect)
                .maxCreateConnectionTime(timeouts.connect)
                .build(),
        )
        try {
            val config = R2dbcDatabaseConfig.Builder().apply {
                connectionFactoryOptions = options
                // One attempt: Exposed's default of three would retry a refused connection three times inside the call's bound.
                defaultMaxAttempts = 1
                defaultQueryTimeout = timeouts.statement.toSeconds().toInt()
            }
            val database = R2dbcDatabase.connect(connectionFactory = pool, databaseConfig = config)
            try {
                return use(database)
            } finally {
                // `connect` registers the database process-wide; this one lives for one call.
                TransactionManager.closeAndUnregister(database)
            }
        } finally {
            pool.disposeLater().onErrorComplete().block()
        }
    }

    private fun migrate() {
        // pgjdbc's defaults wait forever to connect, to log in and on every read; Flyway never retries (a run is not a service).
        val jdbc = "${url.jdbc}?connectTimeout=${timeouts.connect.toSeconds()}&loginTimeout=${timeouts.connect.toSeconds()}" +
            "&socketTimeout=${timeouts.statement.toSeconds()}"
        Flyway.configure()
            .dataSource(jdbc, USER, password)
            .locations("classpath:db/migration")
            // An older release (the hourly agent may still run one) must keep working on a store a newer release migrated: it
            // ignores the migrations it does not know. Flyway's default, pinned so a version bump cannot change it silently.
            .ignoreMigrationPatterns("*:future")
            .connectRetries(0)
            .cleanDisabled(true)
            .load()
            .migrate()
    }

    private fun r2dbcOptions(): ConnectionFactoryOptions = ConnectionFactoryOptions.parse(url.r2dbc).mutate()
        .option(ConnectionFactoryOptions.USER, USER)
        .option(ConnectionFactoryOptions.PASSWORD, password)
        .option(PostgresqlConnectionFactoryProvider.APPLICATION_NAME, "anubis")
        .option(ConnectionFactoryOptions.CONNECT_TIMEOUT, timeouts.connect)
        // The server ends a session that sits idle inside a transaction: the backstop for a client that stopped talking mid-write.
        .option(PostgresqlConnectionFactoryProvider.OPTIONS, mapOf("idle_in_transaction_session_timeout" to IDLE_IN_TRANSACTION_MS))
        .build()

    /** The cause at the bottom of [error]'s chain (the driver's own message), capped so a cyclic chain ends. */
    private fun innermost(error: Throwable): Throwable = generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH).last()

    companion object {
        private const val USER = "anubis"
        private const val POOL_SIZE = 2
        private const val IDLE_IN_TRANSACTION_MS = "60000"
        private const val MAX_CAUSE_DEPTH = 8

        /** The store at [url]; nothing connects until its first call. */
        fun connect(url: StoreUrl, password: String, timeouts: StoreTimeouts = StoreTimeouts.DEFAULT): PostgresStore =
            PostgresStore(url, password, timeouts)
    }
}
