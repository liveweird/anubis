package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.ReportSummary
import java.time.Duration
import java.time.Instant

/**
 * One `--due` run's dealings with the known pairs (M2-8, M5-2, DESIGN.md §7.2), through the [session]'s store: it [join]s what 6.8
 * returned (remembering it, and with [olderThanDays] adding the known pairs Toadie has given no row-level answer for that long, at
 * most [DueWork.MAX_KNOWN_REPOS] repos' worth), and [learn]s from Toadie's answers (marking the pairs it answered a row for and the
 * ones it accepted one for, forgetting the ones it said no longer exist). [now] is the run's clock reading: the time pairs are seen,
 * tried and reported at, and what the cut-off counts back from. [storeOn] is false for `--no-store`.
 */
internal class KnownPairs(
    private val session: StoreSession,
    private val now: Instant,
    private val olderThanDays: Int?,
    private val storeOn: Boolean,
) {
    private var remembered = 0
    private var added = 0
    private var heldBack = 0
    private var forgotten = 0

    /** Why known pairs could not be assessed beside the due work; one note each, and the run is an `ERROR`. */
    var unassessable: List<String> = emptyList()
        private set

    /** [polled], its pairs remembered and, when asked, the stale known pairs of the packs that answered added to what is assessed. */
    fun join(polled: DueWork, planner: Planner): DueWork {
        remembered = remember(polled.pairs())
        if (olderThanDays == null) return polled
        val stale = stalePairs(now.minus(Duration.ofDays(olderThanDays.toLong())))
        val joined = polled.withKnown(planner, stale)
        added = joined.added
        heldBack = joined.heldBack
        unassessable = joined.notes
        return joined.work
    }

    /**
     * What Toadie's answers teach the store: a pair it answered a row for is tried as of [now] and one it accepted a row for is
     * reported as of [now], so a pair it skipped or refused waits as long as an accepted one; one whose row says it no longer exists
     * (`NOT_IN_SCOPE`, `RULE_NOT_ACTIVE`, `UNKNOWN_ENTITY`, `UNKNOWN_RULE`) is forgotten. A request that failed as a whole taught
     * nothing: its pairs are neither marked nor forgotten, and the next run takes them again.
     */
    fun learn(summary: ReportSummary) {
        mark(summary.tried, summary.accepted)
        forgotten = forget(summary.gone)
    }

    /**
     * The run's one line about the known pairs, or null when the store was not used for them (`--no-store`, or no `--known-older-than`
     * and nothing remembered or forgotten) or failed (the `store:` note says so, and the counts of a store that gave up would read as
     * fact): `known pairs: 2 remembered, 1 added (last tried over 7 days ago), 0 forgotten`; when the cap held some back,
     * `1 added (last tried over 7 days ago; 3 held back for the next run)`; without `--known-older-than` there is nothing added to say.
     */
    fun line(): String? = when {
        !storeOn || session.trouble.isNotEmpty() -> null
        olderThanDays != null -> "known pairs: $remembered remembered, $added added (last tried over $olderThanDays days ago" +
            "${held()}), $forgotten forgotten"
        remembered + forgotten > 0 -> "known pairs: $remembered remembered, $forgotten forgotten"
        else -> null
    }

    /** Remembers [pairs], the records 6.8 listed; how many were (0 for none, `--no-store` or a store that failed; none never opens it). */
    private fun remember(pairs: List<KnownPair>): Int = session.withStore(pairs.isNotEmpty(), 0) { it.rememberPairs(pairs, now) }

    /** The known pairs Toadie has given no row-level answer for since [cutoff], the longest-waiting first; none if the store is off. */
    private fun stalePairs(cutoff: Instant): List<KnownPair> = session.withStore(true, emptyList()) { it.stalePairs(cutoff) }

    /** Records that Toadie answered a row for each of [tried] and accepted one for each of [reported] (a subset of [tried]). */
    private fun mark(tried: List<PairKey>, reported: List<PairKey>) {
        session.withStore(tried.isNotEmpty(), 0) { it.markPairs(tried, reported, now) }
    }

    /** Forgets [keys] (6.9 said the pair no longer exists); how many were known, 0 when the store is off or failed. */
    private fun forget(keys: List<PairKey>): Int = session.withStore(keys.isNotEmpty(), 0) { it.forgetPairs(keys) }

    private fun held() = if (heldBack > 0) "; $heldBack held back for the next run" else ""
}
