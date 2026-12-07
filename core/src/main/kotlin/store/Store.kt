package ch.nokillswit.anubis.store

import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Run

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
