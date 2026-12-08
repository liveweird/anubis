package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.PackId
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.toList
import org.jetbrains.exposed.v1.core.LongColumnType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.TextColumnType
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update

/**
 * The known pairs' upsert (V4): a pair 6.8 lists for the first time inserts, with `first_seen_at` = `last_seen_at` = the time; one it
 * lists again updates only where it was seen last and the repository it was seen with, and never `last_reported_at`, which only Toadie's
 * acceptance of a row moves ([setPairsReported]). `RETURNING 1` makes each pair an answer row, so the rows that come back are the
 * pairs remembered. Every `?` is cast because the R2DBC driver sends them untyped.
 */
private const val REMEMBER_PAIR = """
INSERT INTO known_pairs (rule, pack, entity_id, repo, first_seen_at, last_seen_at)
VALUES (CAST(? AS text), CAST(? AS text), CAST(? AS int8), CAST(? AS text), CAST(? AS int8), CAST(? AS int8))
ON CONFLICT (rule, pack, entity_id) DO UPDATE SET repo = EXCLUDED.repo, last_seen_at = EXCLUDED.last_seen_at
RETURNING 1"""

/** Remembers [pairs] as seen at [at] (epoch ms); how many were inserted or updated. */
internal suspend fun R2dbcTransaction.upsertPairs(pairs: Collection<KnownPair>, at: Long): Int = pairs.sumOf { pair ->
    val args = listOf(
        TextColumnType() to pair.key.rule,
        TextColumnType() to pair.key.pack.value,
        LongColumnType() to pair.key.entityId,
        TextColumnType() to pair.repo,
        LongColumnType() to at,
        LongColumnType() to at,
    )
    // `exec` answers a nullable flow of the returned rows; listOfNotNull counts them without a branch of its own.
    listOfNotNull(exec(REMEMBER_PAIR, args, StatementType.SELECT) { 1 }).sumOf { it.count() }
}

/**
 * The known pairs Toadie has not had a row for since [cutoff] (epoch ms): never (`last_reported_at` is null) or at [cutoff] or
 * earlier, in the order of (repo, pack, rule, entity id).
 */
internal suspend fun R2dbcTransaction.readStalePairs(cutoff: Long): List<KnownPair> =
    KnownPairsTable.selectAll()
        .where { KnownPairsTable.lastReportedAt.isNull() or (KnownPairsTable.lastReportedAt lessEq cutoff) }
        .orderBy(
            KnownPairsTable.repo to SortOrder.ASC,
            KnownPairsTable.pack to SortOrder.ASC,
            KnownPairsTable.rule to SortOrder.ASC,
            KnownPairsTable.entityId to SortOrder.ASC,
        )
        .toList()
        .map {
            KnownPair(
                PairKey(it[KnownPairsTable.rule], PackId(it[KnownPairsTable.pack]), it[KnownPairsTable.entityId]),
                it[KnownPairsTable.repo],
            )
        }

private fun PairKey.matches(): Op<Boolean> =
    (KnownPairsTable.rule eq rule) and (KnownPairsTable.pack eq pack.value) and (KnownPairsTable.entityId eq entityId)

/** Sets `last_reported_at` of each of [keys] to [at] (epoch ms); how many pairs there were to set (a key that is not known is skipped). */
internal suspend fun R2dbcTransaction.setPairsReported(keys: Collection<PairKey>, at: Long): Int =
    keys.sumOf { key -> KnownPairsTable.update({ key.matches() }) { it[lastReportedAt] = at } }

/** Deletes [keys]; how many pairs there were to delete (a key that is not known is skipped). */
internal suspend fun R2dbcTransaction.deletePairs(keys: Collection<PairKey>): Int =
    keys.sumOf { key -> KnownPairsTable.deleteWhere { key.matches() } }
