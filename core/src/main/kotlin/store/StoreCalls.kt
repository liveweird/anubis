package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.engine.daemonThreads
import ch.nokillswit.anubis.model.oneLine
import io.r2dbc.pool.ConnectionPool
import io.r2dbc.pool.ConnectionPoolConfiguration
import io.r2dbc.postgresql.PostgresqlConnectionFactoryProvider
import io.r2dbc.spi.ConnectionFactories
import io.r2dbc.spi.ConnectionFactoryOptions
import kotlinx.coroutines.runBlocking
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabase
import org.jetbrains.exposed.v1.r2dbc.R2dbcDatabaseConfig
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.r2dbc.transactions.suspendTransaction
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The bounded calls both sides of the store make (`.claude/docs/persistence.md` "Calls and bounds"): [PostgresStore] writes as the
 * `anubis` user, [PostgresHistory] reads as the report role. Nothing connects at construction. The first call runs [prepare] (the
 * writer migrates the schema; the reader never does), then each call opens a pool of two connections for itself as [user] and
 * disposes it when it ends. The calls are synchronous: the coroutine runs under `runBlocking` on a worker thread, and the caller
 * waits for it at most [StoreTimeouts.call]. Every failure, a time-out included, is a [StoreException] that names the store's URL
 * and never carries the password.
 */
internal class StoreCalls(
    private val url: StoreUrl,
    private val user: String,
    private val password: String,
    private val timeouts: StoreTimeouts,
    private val prepare: () -> Unit = {},
) {
    private val workers = Executors.newCachedThreadPool(daemonThreads("anubis-store"))

    // Once per store, on the first call's thread (so inside its time-out); a failure is not remembered: the next call tries again.
    private val options: ConnectionFactoryOptions by lazy {
        prepare()
        r2dbcOptions()
    }

    /**
     * Runs [block] in one transaction, a read-only one when [readOnly] (the server refuses any write in it); [what] finishes "the
     * store at URL could not ...", [ifTimedOut] is added to the time-out message.
     */
    fun <T> call(what: String, ifTimedOut: String, readOnly: Boolean = false, block: suspend R2dbcTransaction.() -> T): T {
        val answer = workers.submit<T> {
            pooled { database -> runBlocking { suspendTransaction(database, readOnly = readOnly) { block() } } }
        }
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

    private fun r2dbcOptions(): ConnectionFactoryOptions = ConnectionFactoryOptions.parse(url.r2dbc).mutate()
        .option(ConnectionFactoryOptions.USER, user)
        .option(ConnectionFactoryOptions.PASSWORD, password)
        .option(PostgresqlConnectionFactoryProvider.APPLICATION_NAME, user)
        .option(ConnectionFactoryOptions.CONNECT_TIMEOUT, timeouts.connect)
        // The server ends a session that sits idle inside a transaction: the backstop for a client that stopped talking mid-write.
        .option(PostgresqlConnectionFactoryProvider.OPTIONS, mapOf("idle_in_transaction_session_timeout" to IDLE_IN_TRANSACTION_MS))
        .build()

    /** The cause at the bottom of [error]'s chain (the driver's own message), capped so a cyclic chain ends. */
    private fun innermost(error: Throwable): Throwable = generateSequence(error) { it.cause }.take(MAX_CAUSE_DEPTH).last()

    private companion object {
        const val POOL_SIZE = 2
        const val IDLE_IN_TRANSACTION_MS = "60000"
        const val MAX_CAUSE_DEPTH = 8
    }
}
