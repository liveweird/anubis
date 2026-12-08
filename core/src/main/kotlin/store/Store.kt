package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Run
import java.time.Instant

/**
 * The history store (DESIGN.md §10.2, M3-1): the runs a sweep kept, and the baselines the ratchet thresholds are judged against
 * (C9, M2-2). Synchronous: a caller is a batch job with nothing else to do while the store answers. Every method either answers
 * or throws a [StoreException]; none blocks without a bound.
 */
interface Store {
    /** The accepted value of each of [keys] the store has one for; a key it has none for is absent (its ratchet holds). */
    fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double>

    /**
     * Keeps [run] as a [kind] run (its results, their measurements) and advances the baselines of the ratchet thresholds that were
     * measured to a strictly better value, whatever the verdict. All or nothing: a run the store refuses leaves nothing behind.
     * The answer also carries the score each result had last time ([Recorded.previous]), read in the same transaction before
     * anything is inserted.
     */
    fun record(run: Run, kind: RunKind): Recorded

    /**
     * The baselines the store holds, in the order of (repo, pack, check, measurement), narrowed to [repo] (a `RepoRef.address`) and
     * to [pack] when given: `anubis baseline list`.
     */
    fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline>

    /**
     * Re-accepts a baseline (DESIGN.md Q15): sets it to [acceptance]'s measurement as the newest kept result of its repo and pack
     * measured it, provided that value is the one [acceptance] names (the one the user reviewed), and writes the acceptance down,
     * both in one transaction taken after every earlier keep has committed. A refusal ([AcceptanceOutcome.Refused]) changes nothing.
     */
    fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome

    /**
     * Remembers [pairs], the records 6.8 listed at [at] (DESIGN.md §7.2, M2-8): a new pair is inserted, one already known has its
     * repository and its last-seen time updated and nothing else changed. One transaction, no keep lock (a statement per pair, and
     * nothing here reads what a keep writes). Answers how many were remembered; no pairs is an answer that never connects.
     */
    fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int

    /**
     * The known pairs Toadie has had no accepted row for since [cutoff]: never, or at [cutoff] or earlier (so a cut-off of "now" asks
     * for every pair), in the order of (repo, pack, rule, entity id).
     */
    fun stalePairs(cutoff: Instant): List<KnownPair>

    /**
     * Records that Toadie accepted a row (stored, or a duplicate of one) for each of [keys] at [at]. A key that is not known is
     * skipped. Answers how many pairs were marked; no keys is an answer that never connects.
     */
    fun markPairsReported(keys: Collection<PairKey>, at: Instant): Int

    /** Forgets [keys], which 6.9 answered `NOT_IN_SCOPE` or `RULE_NOT_ACTIVE` for; how many were known. No keys never connects. */
    fun forgetPairs(keys: Collection<PairKey>): Int
}

/**
 * A baseline as the store holds it: its value, when it was set, and the run whose value it is. [acceptedBecause] is the reason an
 * acceptance gave when it was set that way (`anubis baseline accept`), `null` when a kept run advanced it.
 */
data class StoredBaseline(
    val repo: String,
    val pack: PackId,
    val measurement: MeasurementRef,
    val value: Double,
    val setAt: Instant,
    val runId: String,
    val acceptedBecause: String?,
)

/**
 * What the user asks `anubis baseline accept` for: the baseline of [measurement] in [pack] for [repo] (a `RepoRef.address`) is to
 * become [value], the value of the newest kept result as the user reviewed it (a newer kept value is refused), because of
 * [reason], which must say something and fit [MAX_REASON_LENGTH].
 */
data class BaselineAcceptance(
    val repo: String,
    val pack: PackId,
    val measurement: MeasurementRef,
    val value: Double,
    val reason: String,
) {
    init {
        require(reason.isNotBlank()) { "the reason must say why the regression is justified" }
        require(reason.length <= MAX_REASON_LENGTH) { "the reason must be at most $MAX_REASON_LENGTH characters" }
    }

    companion object {
        const val MAX_REASON_LENGTH = 500
    }
}

/** What an acceptance came to. */
sealed interface AcceptanceOutcome {
    /** The baseline is now [newValue] (it was [oldValue], `null` when there was none), taken from result [resultId] of run [runId]. */
    data class Accepted(val oldValue: Double?, val newValue: Double, val resultId: Long, val runId: String) : AcceptanceOutcome

    /** Nothing was changed, for [why]: one line naming what was looked for. */
    data class Refused(val why: String) : AcceptanceOutcome
}

/** What kept a run: `--due` (what Toadie asked for) or a sweep over the targets file (`--all`). */
enum class RunKind { DUE, SWEEP }

/**
 * What a kept run added: [results] rows (one per pack and repo), and the [baselines] it set or advanced. [previous] is the score of
 * the newest earlier kept result of the same (repo address, pack id) that has one, of either run kind: the "last time" a score's
 * change is told against (DESIGN.md §10.1). A pair with no earlier scored result is absent.
 */
data class Recorded(val results: Int, val baselines: Int, val previous: Map<Pair<String, PackId>, Int> = emptyMap())

/** The store could not answer; [message] says why, in one line, and never carries the password. */
class StoreException(message: String, cause: Throwable) : Exception(message, cause)
