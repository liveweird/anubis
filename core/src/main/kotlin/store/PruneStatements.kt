package ch.nokillswit.anubis.store

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.max
import org.jetbrains.exposed.v1.core.min
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import java.time.Instant

// Retention of old runs (0.29.0, `anubis store prune`): never automatic, nothing in the runner calls it.

/** `results` with a plain `Long` id, so a subquery over it can be matched with the detail tables' `result_id`. */
private object ResultIds : Table("results") {
    val id = long("id")
    val runId = text("run_id")
}

/**
 * What a prune found, or did when [deleted]: the [runs] it removes (and the [results], with their measurements, checks, thresholds,
 * and [findings], that hang off them), when the oldest and the newest of them started, and how many runs older than the cut-off it
 * [spared] because the overview, a trend or a baseline still refers to them.
 */
data class Pruned(
    val runs: Int,
    val results: Int,
    val findings: Int,
    val oldest: Instant?,
    val newest: Instant?,
    val spared: Int,
    val deleted: Boolean,
)

/**
 * The runs the prune never touches, whatever their age: for each (repo, pack) the run of its newest kept result (what the overview and
 * the trend show), the run of the newest EARLIER result that has a score (the overview's "since last" arrow, [lastScore]'s rule), the run
 * every baseline was set by, and the run of every result a baseline acceptance names.
 */
private suspend fun R2dbcTransaction.sparedRunIds(): Set<String> {
    val newest = ResultsTable.select(ResultsTable.id, ResultsTable.runId, ResultsTable.repo, ResultsTable.pack)
        .withDistinctOn(ResultsTable.repo, ResultsTable.pack)
        .orderBy(ResultsTable.repo to SortOrder.ASC, ResultsTable.pack to SortOrder.ASC, ResultsTable.id to SortOrder.DESC)
        .toList()
    val earlier = newest.mapNotNull { row ->
        ResultsTable.select(ResultsTable.runId)
            .where {
                (ResultsTable.repo eq row[ResultsTable.repo]) and (ResultsTable.pack eq row[ResultsTable.pack]) and
                    ResultsTable.score.isNotNull() and (ResultsTable.id less row[ResultsTable.id].value)
            }
            .orderBy(ResultsTable.id, SortOrder.DESC)
            .limit(1)
            .map { it[ResultsTable.runId] }
            .toList()
            .firstOrNull()
    }
    val baselines = BaselinesTable.select(BaselinesTable.runId).map { it[BaselinesTable.runId] }.toList()
    val accepted = ResultIds.select(ResultIds.runId)
        .where { ResultIds.id inSubQuery BaselineAcceptancesTable.select(BaselineAcceptancesTable.resultId) }
        .map { it[ResultIds.runId] }
        .toList()
    return (newest.map { it[ResultsTable.runId] } + earlier + baselines + accepted).toSet()
}

/**
 * Counts the runs that started before [startedBefore] (epoch ms) and are not spared ([sparedRunIds]), with what hangs off them, and
 * when [delete] removes them: findings, checks, thresholds, measurements, results, then runs, all in this transaction. A delete takes
 * the keep lock first, so no keep or acceptance moves what is spared between the read and the write. Anything that fails undoes all of it.
 */
internal suspend fun R2dbcTransaction.pruneStoredRuns(startedBefore: Long, delete: Boolean): Pruned {
    if (delete) takeKeepLock()
    val old: Op<Boolean> = RunsTable.startedAt less startedBefore
    val doomed = old and (RunsTable.runId notInList sparedRunIds())
    val doomedRuns = RunsTable.select(RunsTable.runId).where { doomed }
    val doomedResults = ResultIds.select(ResultIds.id).where { ResultIds.runId inSubQuery doomedRuns }
    val oldRuns = RunsTable.selectAll().where { old }.count().toInt()
    val stats = RunsTable.select(RunsTable.runId.count(), RunsTable.startedAt.min(), RunsTable.startedAt.max()).where { doomed }.single()
    val runs = stats[RunsTable.runId.count()].toInt()
    val results = ResultIds.selectAll().where { ResultIds.runId inSubQuery doomedRuns }.count().toInt()
    val findings = FindingsTable.selectAll().where { FindingsTable.resultId inSubQuery doomedResults }.count().toInt()
    if (delete) {
        FindingsTable.deleteWhere { resultId inSubQuery doomedResults }
        ChecksTable.deleteWhere { resultId inSubQuery doomedResults }
        ThresholdsTable.deleteWhere { resultId inSubQuery doomedResults }
        MeasurementsTable.deleteWhere { resultId inSubQuery doomedResults }
        ResultIds.deleteWhere { runId inSubQuery doomedRuns }
        RunsTable.deleteWhere { runId inSubQuery doomedRuns }
    }
    return Pruned(
        runs, results, findings,
        stats[RunsTable.startedAt.min()]?.let(Instant::ofEpochMilli),
        stats[RunsTable.startedAt.max()]?.let(Instant::ofEpochMilli),
        oldRuns - runs, delete,
    )
}

/** The [Retention] of a [PostgresStore]: one bounded call, a read-only one for the dry run. */
internal class PostgresRetention(private val calls: StoreCalls) : Retention {
    override fun pruneRuns(startedBefore: Instant, delete: Boolean): Pruned =
        if (delete) {
            calls.call("prune the runs", " (they may have been pruned)") { pruneStoredRuns(startedBefore.toEpochMilli(), true) }
        } else {
            calls.call("count the runs to prune", "", readOnly = true) { pruneStoredRuns(startedBefore.toEpochMilli(), false) }
        }
}
