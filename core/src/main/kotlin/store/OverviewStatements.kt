package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Verdict
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll

// The read side's cross-repo views (`History`): the newest result of every pair, and one pair's results. Both ride the index
// `results (repo, pack, id DESC)`.

/**
 * The newest kept result of each (repo, pack), at most [limit] pairs in repo, pack order, and whether more pairs are kept. Each
 * result is a [summaries] one, so its `previousScore` is `lastScore`, the run report's and the 6.9 message's rule.
 */
internal suspend fun R2dbcTransaction.readOverview(limit: Int): KeptOverview {
    // One id more than asked tells "truncated". DISTINCT ON is a Unique over an ordered scan of the index: no sort, but linear in the
    // number of kept results, not in the number of pairs.
    val newest = ResultsTable.select(ResultsTable.id)
        .withDistinctOn(ResultsTable.repo, ResultsTable.pack)
        .orderBy(ResultsTable.repo to SortOrder.ASC, ResultsTable.pack to SortOrder.ASC, ResultsTable.id to SortOrder.DESC)
        .limit(limit + 1)
        .toList()
        .map { it[ResultsTable.id].value }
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
