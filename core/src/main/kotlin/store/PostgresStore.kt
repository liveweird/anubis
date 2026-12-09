package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.Run
import org.flywaydb.core.Flyway
import java.time.Duration
import java.time.Instant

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
 * opens a pool of two connections for itself and disposes it when it ends (a batch job makes one or two calls; [StoreCalls]).
 * Every failure, a time-out included, is a [StoreException] that names the store's URL and never carries the password.
 */
class PostgresStore private constructor(
    private val url: StoreUrl,
    private val password: String,
    private val timeouts: StoreTimeouts,
) : Store {
    private val calls = StoreCalls(url, USER, password, timeouts) {
        // pgjdbc's defaults wait forever to connect, to log in and on every read; Flyway never retries (a run is not a service).
        val jdbc = "${url.jdbc}?connectTimeout=${timeouts.connect.toSeconds()}&loginTimeout=${timeouts.connect.toSeconds()}" +
            "&socketTimeout=${timeouts.statement.toSeconds()}"
        Flyway.configure()
            .dataSource(jdbc, USER, password)
            .locations("classpath:db/migration")
            // An older release (a runner image built before the migration may still be running) must keep working on a store a newer
            // release migrated: it ignores the migrations it does not know. Flyway's default, pinned so a version bump cannot change
            // it silently.
            .ignoreMigrationPatterns("*:future")
            .connectRetries(0)
            .cleanDisabled(true)
            .load()
            .migrate()
    }

    override val retention: Retention = PostgresRetention(calls)

    override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> =
        if (keys.isEmpty()) emptyMap() else calls.call("read the baselines", "") { readBaselines(keys) }

    override fun record(run: Run, kind: RunKind): Recorded =
        calls.call("keep the run", " (it may have been kept)") { keepRun(run, kind) }

    override fun newestRunStart(kind: RunKind): Instant? =
        calls.call("read the newest run", "", readOnly = true) { readNewestRunStart(kind) }?.let(Instant::ofEpochMilli)

    override fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline> =
        calls.call("list the baselines", "", readOnly = true) { listBaselines(repo, pack?.value) }

    override fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome =
        calls.call("accept the baseline", " (it may have been accepted)") { acceptBaseline(acceptance, at.toEpochMilli()) }

    override fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int =
        if (pairs.isEmpty()) 0 else calls.call("remember the known pairs", "") { upsertPairs(pairs, at.toEpochMilli()) }

    override fun stalePairs(cutoff: Instant): List<KnownPair> =
        calls.call("read the known pairs", "", readOnly = true) { readStalePairs(cutoff.toEpochMilli()) }

    override fun markPairs(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int =
        if (tried.isEmpty() && reported.isEmpty()) {
            0
        } else {
            calls.call("mark the known pairs", "") { setPairsMarked(tried, reported, at.toEpochMilli()) }
        }

    override fun forgetPairs(keys: Collection<PairKey>): Int =
        if (keys.isEmpty()) 0 else calls.call("forget the known pairs", "") { deletePairs(keys) }

    override fun recordAttempt(attempt: RunAttempt) {
        calls.call("record the attempt", "") { keepAttempt(attempt) }
    }

    companion object {
        private const val USER = "anubis"

        /**
         * The store's password: the committed literal of `ops/postgres/compose.yaml` (`StoreComposeTest` holds the two equal), the
         * family's way. It is no secret: the boundary is the loopback publishing of the store's port, never widened.
         */
        const val LOCAL_PASSWORD = "anubis"

        /** The store at [url], opened with [password] (the CLI passes [LOCAL_PASSWORD]); nothing connects until its first call. */
        fun connect(url: StoreUrl, password: String, timeouts: StoreTimeouts = StoreTimeouts.DEFAULT): PostgresStore =
            PostgresStore(url, password, timeouts)
    }
}
