package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.CheckId
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.selectAll
import java.time.Instant

// The read side's acceptances (`History`, V3): who-what-why of `anubis baseline accept`, minus who (the store keeps no name). The
// write side, and the baselines' own listing, are `AcceptanceStatements.kt`.

/** Up to [limit] acceptances of ([repo] address, [pack] id), newest first: the read side's (`History.acceptances`). */
internal suspend fun R2dbcTransaction.readAcceptances(repo: String, pack: String, limit: Int): List<KeptAcceptance> =
    BaselineAcceptancesTable.selectAll()
        .where { (BaselineAcceptancesTable.repo eq repo) and (BaselineAcceptancesTable.pack eq pack) }
        .orderBy(BaselineAcceptancesTable.id to SortOrder.DESC)
        .limit(limit)
        .map(::keptAcceptance)
        .toList()

/**
 * The newest acceptance of each measurement of ([repo], [pack]) made before result [resultId] was kept (an acceptance records the
 * newest kept result at its time, so a smaller `result_id` is an acceptance that came first), by (check, measurement).
 */
internal suspend fun R2dbcTransaction.acceptancesBefore(
    repo: String,
    pack: String,
    resultId: Long,
): Map<Pair<String, String>, KeptAcceptance> =
    BaselineAcceptancesTable.selectAll()
        .where {
            (BaselineAcceptancesTable.repo eq repo) and (BaselineAcceptancesTable.pack eq pack) and
                (BaselineAcceptancesTable.resultId less resultId)
        }
        // DISTINCT ON takes the first row of each (check, measurement) in this order, the newest: one row per measurement, whatever the
        // number of acceptances, over the index `baseline_acceptances_pair` (repo, pack, check_id, measurement, id DESC).
        .withDistinctOn(BaselineAcceptancesTable.checkId, BaselineAcceptancesTable.measurement)
        .orderBy(
            BaselineAcceptancesTable.checkId to SortOrder.ASC,
            BaselineAcceptancesTable.measurement to SortOrder.ASC,
            BaselineAcceptancesTable.id to SortOrder.DESC,
        )
        .map(::keptAcceptance)
        .toList()
        .associateBy { it.check.value to it.measurement }

private fun keptAcceptance(row: ResultRow) = KeptAcceptance(
    id = row[BaselineAcceptancesTable.id],
    check = CheckId(row[BaselineAcceptancesTable.checkId]),
    measurement = row[BaselineAcceptancesTable.measurement],
    oldValue = row[BaselineAcceptancesTable.oldValue],
    newValue = row[BaselineAcceptancesTable.newValue],
    reason = row[BaselineAcceptancesTable.reason],
    acceptedAt = Instant.ofEpochMilli(row[BaselineAcceptancesTable.acceptedAt]),
    resultId = row[BaselineAcceptancesTable.resultId],
)
