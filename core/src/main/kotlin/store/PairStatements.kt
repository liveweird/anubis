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
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.statements.StatementType
import org.jetbrains.exposed.v1.r2dbc.R2dbcTransaction
import org.jetbrains.exposed.v1.r2dbc.deleteWhere
import org.jetbrains.exposed.v1.r2dbc.select
import org.jetbrains.exposed.v1.r2dbc.selectAll
import org.jetbrains.exposed.v1.r2dbc.update

/**
 * The known pairs' upsert (V4): a pair 6.8 lists for the first time inserts, with `first_seen_at` = `last_seen_at` = the time; one it
 * lists again updates only where it was seen last and the repository it was seen with, and never `last_tried_at` or
 * `last_reported_at`, which only Toadie's answers move ([setPairsMarked]). `RETURNING 1` makes each pair an answer row, so the rows
 * that come back are the pairs remembered. Every `?` is cast because the R2DBC driver sends them untyped.
 */
private const val REMEMBER_PAIR = """
INSERT INTO known_pairs (rule, pack, entity_id, repo, first_seen_at, last_seen_at)
VALUES (CAST(? AS text), CAST(? AS text), CAST(? AS int8), CAST(? AS text), CAST(? AS int8), CAST(? AS int8))
ON CONFLICT (rule, pack, entity_id) DO UPDATE SET repo = EXCLUDED.repo, last_seen_at = EXCLUDED.last_seen_at
RETURNING 1"""

/**
 * Remembers [pairs] as seen at [at] (epoch ms); how many were inserted or updated. The repository 6.8 showed for an entity is a
 * property of the entity, so it is also the repository of every other known pair of that entity id (one the listing did not carry).
 */
internal suspend fun R2dbcTransaction.upsertPairs(pairs: Collection<KnownPair>, at: Long): Int {
    val remembered = pairs.sumOf { pair ->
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
    // One repository per entity: the one listed last, should a run list an entity under two.
    for ((entity, address) in pairs.associate { it.key.entityId to it.repo }) {
        KnownPairsTable.update({ (KnownPairsTable.entityId eq entity) and (KnownPairsTable.repo neq address) }) { it[repo] = address }
    }
    return remembered
}

/**
 * The known pairs Toadie has given no row-level answer for since [cutoff] (epoch ms): never tried (`last_tried_at` is null) or tried
 * at [cutoff] or earlier, in the order of `last_tried_at` (never first), repo, pack, rule, entity id. Postgres sorts NULLs last
 * ascending, so the order says so.
 */
internal suspend fun R2dbcTransaction.readStalePairs(cutoff: Long): List<KnownPair> =
    KnownPairsTable.selectAll()
        .where { KnownPairsTable.lastTriedAt.isNull() or (KnownPairsTable.lastTriedAt lessEq cutoff) }
        .orderBy(
            KnownPairsTable.lastTriedAt to SortOrder.ASC_NULLS_FIRST,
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

/**
 * Sets `last_tried_at` of each of [tried] and `last_reported_at` of each of [reported] to [at] (epoch ms); how many of [tried] there
 * were to set (a key that is not known is skipped).
 */
internal suspend fun R2dbcTransaction.setPairsMarked(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Long): Int {
    val marked = tried.sumOf { key -> KnownPairsTable.update({ key.matches() }) { it[lastTriedAt] = at } }
    for (key in reported) KnownPairsTable.update({ key.matches() }) { it[lastReportedAt] = at }
    return marked
}

/** Deletes [keys]; how many pairs there were to delete (a key that is not known is skipped). */
internal suspend fun R2dbcTransaction.deletePairs(keys: Collection<PairKey>): Int =
    keys.sumOf { key -> KnownPairsTable.deleteWhere { key.matches() } }

/**
 * The distinct rules of the known pairs per pack, rules sorted and packs in id order, both in Kotlin (the catalogue page's "adopted
 * by"): a pair stays known until 6.9 says it is gone, so this is what Toadie's due work last listed, not a declaration.
 */
internal suspend fun R2dbcTransaction.readAdoptions(): Map<PackId, List<String>> =
    KnownPairsTable.select(KnownPairsTable.pack, KnownPairsTable.rule)
        .withDistinct()
        .toList()
        .groupBy({ it[KnownPairsTable.pack] }, { it[KnownPairsTable.rule] })
        // Sorted here, by code unit, not by the database: its collation would otherwise decide the order of ADR keys.
        .mapValues { (_, rules) -> rules.sorted() }
        .toSortedMap()
        .mapKeys { (pack, _) -> PackId(pack) }
