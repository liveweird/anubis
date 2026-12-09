package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId

/**
 * The [History] on the store's Postgres, read as the SELECT-only role `anubis_report` of `ops/postgres/report-role.sql` (or any
 * role that may read the tables: the tests also connect as the owner). It never migrates: against a database nobody migrated,
 * [schemaVersion] says `null` and the other reads fail as a [StoreException], which the caller turns into "not ready". Bounds,
 * pools and failures are [StoreCalls]': nothing connects at construction, and every failure is one line without the password.
 */
class PostgresHistory private constructor(
    url: StoreUrl,
    user: String,
    password: String,
    timeouts: StoreTimeouts,
) : History {
    private val calls = StoreCalls(url, user, password, timeouts)

    override fun schemaVersion(): Int? = calls.call("read the schema version", "", readOnly = true) { readSchemaVersion() }

    override fun runs(offset: Long, limit: Int): KeptRuns {
        require(offset >= 0 && limit >= 1) { "a page starts at 0 or later and holds at least one run" }
        return calls.call("read the runs", "", readOnly = true) { readRuns(offset, limit) }
    }

    override fun run(id: RunId): KeptRun? = calls.call("read the run", "", readOnly = true) { readRun(id) }

    override fun result(id: Long): KeptDetail? = calls.call("read the result", "", readOnly = true) { readDetail(id) }

    override fun trend(id: Long, limit: Int): List<TrendPoint> {
        require(limit >= 1) { "a trend holds at least one point" }
        return calls.call("read the trend", "", readOnly = true) { readTrend(id, limit) }
    }

    override fun overview(limit: Int): KeptOverview {
        require(limit >= 1) { "an overview holds at least one pair" }
        return calls.call("read the overview", "", readOnly = true) { readOverview(limit) }
    }

    override fun pairTrend(repo: RepoRef, pack: PackId, offset: Long, limit: Int): KeptPairTrend {
        require(offset >= 0 && limit >= 1) { "a page starts at 0 or later and holds at least one result" }
        return calls.call("read the pair's trend", "", readOnly = true) { readPairTrend(repo.address, pack.value, offset, limit) }
    }

    override fun adoptions(): Map<PackId, List<String>> = calls.call("read the adoptions", "", readOnly = true) { readAdoptions() }

    override fun acceptances(repo: RepoRef, pack: PackId, limit: Int): List<KeptAcceptance> {
        require(limit >= 1) { "a list of acceptances holds at least one" }
        return calls.call("read the acceptances", "", readOnly = true) { readAcceptances(repo.address, pack.value, limit) }
    }

    override fun runnerAttempts(): RunnerAttempts = calls.call("read the runner's attempts", "", readOnly = true) { readRunnerAttempts() }

    companion object {
        /** The role `ops/postgres/report-role.sql` makes: it may read every table and change nothing. */
        const val REPORT_ROLE = "anubis_report"

        /** The history at [url], read as [user] (the report role unless a test says otherwise); nothing connects until its first call. */
        fun connect(
            url: StoreUrl,
            password: String,
            timeouts: StoreTimeouts = StoreTimeouts.DEFAULT,
            user: String = REPORT_ROLE,
        ): PostgresHistory = PostgresHistory(url, user, password, timeouts)
    }
}
