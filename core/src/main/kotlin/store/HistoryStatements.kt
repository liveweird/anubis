package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.ThresholdOutcome
import ch.nokillswit.anubis.model.Verdict
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.alias
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.count
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.wrapAsExpression
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import java.time.Instant

// The read side's listings (`History`): runs, a run and its results. A result's detail and trend are in `DetailStatements.kt`.

internal const val SCHEMA = "public"

/**
 * The newest successfully applied migration's version, or `null` when the schema history is absent (never migrated) or empty;
 * a row without a version (a repeatable migration) is no version.
 */
internal suspend fun R2dbcTransaction.readSchemaVersion(): Int? {
    val migrated = InformationSchemaTables.selectAll()
        .where { (InformationSchemaTables.schema eq SCHEMA) and (InformationSchemaTables.name eq FlywayHistoryTable.tableName) }
        .count() > 0
    if (!migrated) return null
    return FlywayHistoryTable.select(FlywayHistoryTable.version)
        .where { (FlywayHistoryTable.success eq true) and FlywayHistoryTable.version.isNotNull() }
        .map { it[FlywayHistoryTable.version].substringBefore('.').toInt() }
        .toList()
        .maxOrNull()
}

/**
 * The start (epoch ms) of the newest kept run of [kind], or `null` when there is none. `runs (started_at DESC)` serves the order and
 * the kind is a filter on it: a store keeps one `--due` run an hour and one sweep a day, so the newest sweep is found within a day's
 * rows and no index of its own is worth a migration.
 */
internal suspend fun R2dbcTransaction.readNewestRunStart(kind: RunKind): Long? =
    RunsTable.select(RunsTable.startedAt)
        .where { RunsTable.kind eq kind.name }
        .orderBy(RunsTable.startedAt, SortOrder.DESC)
        .limit(1)
        .map { it[RunsTable.startedAt] }
        .firstOrNull()

/** One page of runs, newest first (by start, the run id breaking a tie), with how many results of each verdict they kept. */
internal suspend fun R2dbcTransaction.readRuns(offset: Long, limit: Int): KeptRuns {
    val total = RunsTable.selectAll().count()
    val headers = RunsTable.selectAll()
        .orderBy(RunsTable.startedAt to SortOrder.DESC, RunsTable.runId to SortOrder.DESC)
        .limit(limit)
        .offset(offset)
        .map(::header)
        .toList()
    val verdicts = verdictCounts(headers.map { it.id.value })
    return KeptRuns(headers.map { KeptRunItem(it, verdicts.getOrDefault(it.id.value, emptyMap())) }, total)
}

/** The run [id] with its results in the order they were kept, or `null`. */
internal suspend fun R2dbcTransaction.readRun(id: RunId): KeptRun? {
    val header = RunsTable.selectAll().where { RunsTable.runId eq id.value }.map(::header).firstOrNull() ?: return null
    val rows = ResultsTable.selectAll().where { ResultsTable.runId eq id.value }.orderBy(ResultsTable.id).toList()
    return KeptRun(header, summaries(rows))
}

private fun header(row: ResultRow) = KeptRunHeader(
    id = RunId(row[RunsTable.runId]),
    kind = RunKind.valueOf(row[RunsTable.kind]),
    anubisVersion = row[RunsTable.anubisVersion],
    startedAt = Instant.ofEpochMilli(row[RunsTable.startedAt]),
    finishedAt = Instant.ofEpochMilli(row[RunsTable.finishedAt]),
)

/** Per run id of [runIds], how many results of each verdict it kept. */
private suspend fun R2dbcTransaction.verdictCounts(runIds: List<String>): Map<String, Map<Verdict, Int>> {
    val results = ResultsTable.id.count()
    return ResultsTable.select(ResultsTable.runId, ResultsTable.verdict, results)
        .where { ResultsTable.runId inList runIds }
        .groupBy(ResultsTable.runId, ResultsTable.verdict)
        .toList()
        .groupBy({ it[ResultsTable.runId] }, { Verdict.valueOf(it[ResultsTable.verdict]) to it[results].toInt() })
        .mapValues { it.value.toMap() }
}

/**
 * The last time's score of each result of [ids] that has one: the score of the newest result of its (repo, pack) with a lower id and
 * a score, which is [lastScore]'s rule over the results kept before it, as one statement with a probe of the index `results (repo,
 * pack, id DESC)` per result (a correlated subquery, `LIMIT 1`) instead of one statement each.
 */
private suspend fun R2dbcTransaction.previousScores(ids: List<Long>): Map<Long, Int> {
    val current = ResultsTable.alias("current_result")
    val earlier = ResultsTable.alias("earlier_result")
    val score = wrapAsExpression<Int>(
        earlier.select(earlier[ResultsTable.score])
            .where {
                (earlier[ResultsTable.repo] eq current[ResultsTable.repo]) and
                    (earlier[ResultsTable.pack] eq current[ResultsTable.pack]) and
                    earlier[ResultsTable.score].isNotNull() and
                    (earlier[ResultsTable.id] less current[ResultsTable.id])
            }
            .orderBy(earlier[ResultsTable.id], SortOrder.DESC)
            .limit(1),
    )
    return current.select(current[ResultsTable.id], score).where { current[ResultsTable.id] inList ids }.toList()
        .mapNotNull { row -> row[score]?.let { row[current[ResultsTable.id]].value to it } }
        .toMap()
}

/**
 * The summaries of [rows] (rows of `results`): each with its threshold counts and the last time's score, which is [lastScore]
 * over the results kept before it, the rule the 6.9 message's delta uses, read for all of them in one statement ([previousScores]).
 */
internal suspend fun R2dbcTransaction.summaries(rows: List<ResultRow>): List<KeptResultSummary> {
    val ids = rows.map { it[ResultsTable.id].value }
    val previous = previousScores(ids)
    val perOutcome = ThresholdsTable.ordinal.count()
    val outcomes = ThresholdsTable.select(ThresholdsTable.resultId, ThresholdsTable.outcome, perOutcome)
        .where { ThresholdsTable.resultId inList ids }
        .groupBy(ThresholdsTable.resultId, ThresholdsTable.outcome)
        .toList()
        .groupBy { it[ThresholdsTable.resultId] }
    return rows.map { row ->
        val id = row[ResultsTable.id].value
        val counts = outcomes.getOrDefault(id, emptyList()).associate { it[ThresholdsTable.outcome] to it[perOutcome].toInt() }
        KeptResultSummary(
            id = id,
            repo = row[ResultsTable.repo],
            name = RepoRef.of(row[ResultsTable.repo]).name,
            pack = PackId(row[ResultsTable.pack]),
            verdict = Verdict.valueOf(row[ResultsTable.verdict]),
            score = row[ResultsTable.score],
            previousScore = previous[id],
            commit = row[ResultsTable.commitSha],
            thresholds = counts.values.sum(),
            breaking = counts.getOrDefault(ThresholdOutcome.BREAKS.name, 0),
        )
    }
}
