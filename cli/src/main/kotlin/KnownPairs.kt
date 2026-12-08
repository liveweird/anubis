package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Planner
import ch.nokillswit.anubis.toadie.DueWork
import ch.nokillswit.anubis.toadie.ReportSummary
import java.time.Duration
import java.time.Instant

/**
 * One `--due` run's dealings with the known pairs (M2-8, M5-2, DESIGN.md §7.2), through the [session]'s store: it [join]s what 6.8
 * returned (remembering it, and with [olderThanDays] adding the known pairs Toadie has had no accepted row for that long), and
 * [learn]s from Toadie's answers (marking the pairs it accepted, forgetting the ones it called out of scope). [now] is the run's clock
 * reading: the time pairs are seen and reported at, and what the cut-off counts back from. [storeOn] is false for `--no-store`.
 */
internal class KnownPairs(
    private val session: StoreSession,
    private val now: Instant,
    private val olderThanDays: Int?,
    private val storeOn: Boolean,
) {
    private var remembered = 0
    private var added = 0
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
        unassessable = joined.notes
        return joined.work
    }

    /**
     * What Toadie's answers teach the store: a pair it accepted a row for is reported as of [now], one it answered `NOT_IN_SCOPE` or
     * `RULE_NOT_ACTIVE` for is forgotten, any other answer changes nothing.
     */
    fun learn(summary: ReportSummary) {
        session.markReported(summary.accepted, now)
        forgotten = session.forget(summary.gone)
    }

    /**
     * The run's one line about the known pairs, or null when the store was not used for them (`--no-store`, or no `--known-older-than`
     * and nothing remembered or forgotten): `known pairs: 2 remembered, 1 added (last reported over 7 days ago), 0 forgotten`; without
     * `--known-older-than` there is nothing added to say.
     */
    fun line(): String? = when {
        !storeOn -> null
        olderThanDays != null -> "known pairs: $remembered remembered, $added added (last reported over $olderThanDays days ago), " +
            "$forgotten forgotten"
        remembered + forgotten > 0 -> "known pairs: $remembered remembered, $forgotten forgotten"
        else -> null
    }
}
