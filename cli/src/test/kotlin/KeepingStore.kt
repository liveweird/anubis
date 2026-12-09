package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.Pruned
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.Retention
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoredBaseline
import java.time.Instant

/**
 * The known pairs as the store keeps them (V4), in memory: what the CLI tests' stores share. [failures] names the operations that
 * fail (`remember`, `stale`, `mark`, `forget`) and why, as a store that cannot answer does. Its stale query orders as Postgres's does
 * (`last_tried_at` NULLS FIRST, repo, pack, rule, entity id), and a repository 6.8 shows for an entity moves all the entity's pairs.
 */
class KnownPairsMemory {
    data class Row(
        var repo: String,
        val firstSeenAt: Instant,
        var lastSeenAt: Instant,
        var lastTriedAt: Instant?,
        var lastReportedAt: Instant?,
    )

    val rows = linkedMapOf<PairKey, Row>()
    val failures = mutableMapOf<String, String>()

    private fun <T> operation(name: String, body: () -> T): T {
        failures[name]?.let { throw StoreException(it, IllegalStateException(it)) }
        return body()
    }

    fun remember(pairs: Collection<KnownPair>, at: Instant): Int = operation("remember") {
        pairs.forEach { pair ->
            val row = rows[pair.key]
            if (row == null) rows[pair.key] = Row(pair.repo, at, at, null, null) else row.also { it.repo = pair.repo }.lastSeenAt = at
        }
        pairs.forEach { pair -> rows.forEach { (key, row) -> if (key.entityId == pair.key.entityId) row.repo = pair.repo } }
        pairs.size
    }

    fun stale(cutoff: Instant): List<KnownPair> = operation("stale") {
        rows.filter { (_, row) -> row.lastTriedAt.let { it == null || it <= cutoff } }.entries
            .sortedWith(
                compareBy<Map.Entry<PairKey, Row>, Instant?>(nullsFirst()) { it.value.lastTriedAt }
                    .thenBy { it.value.repo }.thenBy { it.key.pack.value }.thenBy { it.key.rule }.thenBy { it.key.entityId },
            )
            .map { (key, row) -> KnownPair(key, row.repo) }
    }

    fun mark(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int = operation("mark") {
        reported.forEach { key -> rows[key]?.lastReportedAt = at }
        tried.count { key -> rows[key]?.also { it.lastTriedAt = at } != null }
    }

    fun forget(keys: Collection<PairKey>): Int = operation("forget") { keys.count { rows.remove(it) != null } }

    /** A known pair that was last tried, and its row accepted, at [triedAt] (null: never), first and last seen long ago. */
    fun know(rule: String, pack: String, entityId: Long, repo: String, triedAt: Instant?) {
        val seen = Instant.parse("2026-11-01T00:00:00Z")
        rows[PairKey(rule, PackId(pack), entityId)] = Row(repo, seen, seen, triedAt, triedAt)
    }
}

/** A store that knows no baseline and keeps every run it is given: what the CLI tests that care little about the store plug in. */
class KeepingStore(val pairs: KnownPairsMemory = KnownPairsMemory()) : Store {
    /** The attempts the runs recorded, in order. */
    val attempts = mutableListOf<RunAttempt>()

    override fun newestRunStart(kind: RunKind): Instant? = null

    override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> = emptyMap()

    override fun record(run: Run, kind: RunKind): Recorded = Recorded(run.results.size, 0, emptyMap())

    override fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline> = emptyList()

    override fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome = AcceptanceOutcome.Refused("no result kept")

    override fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int = this.pairs.remember(pairs, at)

    override fun stalePairs(cutoff: Instant): List<KnownPair> = pairs.stale(cutoff)

    override fun markPairs(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int = pairs.mark(tried, reported, at)

    override fun forgetPairs(keys: Collection<PairKey>): Int = pairs.forget(keys)

    override val retention = Retention { _, delete -> Pruned(0, 0, 0, null, null, 0, delete) }

    override fun recordAttempt(attempt: RunAttempt) {
        attempts += attempt
    }
}
