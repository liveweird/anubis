package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Planner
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
        remembered = session.remember(polled.pairs(), now)
        if (olderThanDays == null) return polled
        val stale = session.stalePairs(now.minus(Duration.ofDays(olderThanDays.toLong())))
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
        session.mark(summary.tried, summary.accepted, now)
        forgotten = session.forget(summary.gone)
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

    private fun held() = if (heldBack > 0) "; $heldBack held back for the next run" else ""
}
