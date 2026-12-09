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
     * When the newest kept run of [kind] started, or `null` when the store holds none: the advisory sweep's "since last" (DESIGN.md
     * §5.5) asks it of [RunKind.SWEEP]. A read of the existing `runs` table, nothing is written.
     */
    fun newestRunStart(kind: RunKind): Instant?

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
     * repository and its last-seen time updated and nothing else changed (its tried and reported times stay), and the repository 6.8
     * showed for an entity becomes that of every known pair of the entity, listed or not (the repository is the entity's). One
     * transaction, no keep lock (a statement per pair and one per listed entity, and nothing here reads what a keep writes).
     * Answers how many pairs were remembered; no pairs is an answer that never connects.
     */
    fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int

    /**
     * The known pairs Toadie has given no row-level answer for since [cutoff]: never tried, or last tried at [cutoff] or earlier (so a
     * cut-off of "now" asks for every pair), the never-tried first and then the longest-waiting, each in the order of (repo, pack,
     * rule, entity id): `last_tried_at` NULLS FIRST, repo, pack, rule, entity_id.
     */
    fun stalePairs(cutoff: Instant): List<KnownPair>

    /**
     * Records what Toadie answered at [at], the start of the run: each of [tried] got a row-level answer of any status (accepted,
     * a duplicate, skipped, refused), so its `last_tried_at` is set; each of [reported] had a row accepted (stored, or a duplicate of
     * one), so its `last_reported_at` is set too. A request that failed as a whole answered no row and is in neither. A key that is not
     * known is skipped. Answers how many of [tried] were known; no keys at all is an answer that never connects.
     */
    fun markPairs(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int

    /**
     * Forgets [keys], which 6.9 answered `NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY` or `UNKNOWN_RULE` for (the pair no
     * longer exists); how many were known. No keys never connects.
     */
    fun forgetPairs(keys: Collection<PairKey>): Int

    /**
     * Records [attempt], one run of `anubis run --due` or `--all` (V5, 0.26.0), and in the same transaction deletes the attempts of
     * its kind that started more than [RunAttempt.RETENTION] before it. Nothing here takes the keep lock: an attempt reads nothing a
     * keep writes.
     */
    fun recordAttempt(attempt: RunAttempt)

    /** What the user keeps of the history's size: `anubis store prune` (0.29.0). Never touched by a run. */
    val retention: Retention
}

/** Retention of old runs (0.29.0), apart from [Store] because it is the user's to run and nothing in a run calls it. */
fun interface Retention {
    /**
     * Retention of old runs (0.29.0, `anubis store prune`): the runs that started before [startedBefore], with their results,
     * measurements, checks, thresholds and findings, except these, which are spared: for each repo and pack the run of its newest kept
     * result and of the newest earlier one with a score (the overview's cell and its arrow), the run that set each baseline and the run of
     * each result an acceptance names. Everything else older goes: a pair's trend and history points before [startedBefore], the "since
     * last" of the other pairs' results on a spared run's page, and the app's page for a pruned run (an evidence link to it is a 404).
     * With [delete] false nothing is written (a read-only transaction): the answer says what a delete would remove at this moment. With
     * [delete] true they are removed in ONE transaction, taken after every earlier keep has committed. `run_attempts` and `known_pairs`
     * are never touched.
     */
    fun pruneRuns(startedBefore: Instant, delete: Boolean): Pruned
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
