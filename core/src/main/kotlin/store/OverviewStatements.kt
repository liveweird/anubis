package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.selectAll

// The read side's cross-repo views (`History`): the newest result of every pair, and one pair's results. Both ride the index
// `results (repo, pack, id DESC)`.

/**
 * The id of the newest kept result of each (repo, pack), the first pairs in repo, pack order, as many as the bound asks, by a loose
 * index scan: the first row of the index, then for each pair the first row after it (`(repo, pack) > (previous)`, newest id first).
 * It costs one index descent per pair, not a visit per kept result as the DISTINCT ON it replaces did (`persistence.md`, "The overview
 * read"). The comparison is in the index's own collation, the one `ORDER BY repo, pack` and the prune's DISTINCT ON use, so "the newest
 * result of a pair" is the same rule in all of them. The outer ORDER BY makes the pair order a guarantee rather than the recursive
 * union's emission order, so the recursion visits every pair (one descent each) before the LIMIT. The `?` is cast because the
 * R2DBC driver sends it untyped.
 */
private const val NEWEST_PER_PAIR = """
WITH RECURSIVE newest(id, repo, pack) AS (
    (SELECT id, repo, pack FROM results ORDER BY repo, pack, id DESC LIMIT 1)
    UNION ALL
    SELECT later.id, later.repo, later.pack FROM newest
    CROSS JOIN LATERAL (
        SELECT id, repo, pack FROM results
        WHERE (repo, pack) > (newest.repo, newest.pack)
        ORDER BY repo, pack, id DESC LIMIT 1) later
)
SELECT id FROM newest ORDER BY repo, pack LIMIT CAST(? AS int8)"""

/**
 * The newest kept result of each (repo, pack), at most [limit] pairs in repo, pack order, and whether more pairs are kept. Each
 * result is a [summaries] one, so its `previousScore` is `previousScores`, `lastScore`'s rule, the run report's and the 6.9 message's rule.
 */
internal suspend fun R2dbcTransaction.readOverview(limit: Int): KeptOverview {
    // One id more than asked tells "truncated". `exec` answers a nullable flow of the returned rows; listOfNotNull unwraps it.
    val bound = listOf(LongColumnType() to (limit + 1).toLong())
    val newest = listOfNotNull(exec<Long>(NEWEST_PER_PAIR, bound, StatementType.SELECT) { it.get(0) as Long })
        .flatMap { it.toList().filterNotNull() }
    val ids = newest.take(limit)
    val rows = ResultsTable.selectAll().where { ResultsTable.id inList ids }
        .orderBy(ResultsTable.repo to SortOrder.ASC, ResultsTable.pack to SortOrder.ASC)
        .toList()
    val finished = finishTimes(rows.map { it[ResultsTable.runId] })
    // A result whose run is gone was pruned between the two statements (each sees its own snapshot): it is left out, never a failure.
    val items = summaries(rows).zip(rows).filter { (_, row) -> row[ResultsTable.runId] in finished }.map { (summary, row) ->
        val runId = row[ResultsTable.runId]
        KeptLatest(RunId(runId), finished.getValue(runId), summary)
    }
    return KeptOverview(items, truncated = newest.size > limit)
}

/** One page of the results of ([repo] address, [pack] id), newest first, with how many there are in all. */
internal suspend fun R2dbcTransaction.readPairTrend(repo: String, pack: String, offset: Long, limit: Int): KeptPairTrend {
    val ofPair = (ResultsTable.repo eq repo) and (ResultsTable.pack eq pack)
    val total = ResultsTable.selectAll().where { ofPair }.count()
    val rows = ResultsTable.selectAll().where { ofPair }
        .orderBy(ResultsTable.id, SortOrder.DESC)
        .limit(limit)
        .offset(offset)
        .toList()
    val finished = finishTimes(rows.map { it[ResultsTable.runId] })
    // As in the overview: a result whose run was pruned in between is left out.
    val items = rows.filter { it[ResultsTable.runId] in finished }.map { row ->
        val runId = row[ResultsTable.runId]
        ScorePoint(
            resultId = row[ResultsTable.id].value,
            runId = RunId(runId),
            at = finished.getValue(runId),
            verdict = Verdict.valueOf(row[ResultsTable.verdict]),
            score = row[ResultsTable.score],
            commit = row[ResultsTable.commitSha],
        )
    }
    return KeptPairTrend(items, total)
}
