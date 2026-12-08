package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import java.time.Instant

/**
 * One run's dealings with the history store (DESIGN.md §4.2 component 6, §11): it reads the baselines the plan's ratchets are
 * judged against, keeps the run, and keeps the known pairs (M2-8: remembers, reads, marks and forgets them). The store is opened on
 * first need, never earlier: a run whose plan has no ratchet, whose results are empty and that has no pair to remember or to ask for
 * (a `--due` with nothing due, without `--known-older-than`) never opens it. Trouble never stops a run: it is one `store:` note
 * through [note], after which the session leaves the store alone, and [trouble] makes the run an `ERROR` (unless it has a `FAIL`).
 *
 * @param enabled false for `--no-store`: nothing is read and nothing is kept, silently.
 */
internal class StoreSession(
    private val stacks: Stacks,
    private val url: StoreUrl,
    private val enabled: Boolean,
    private val note: (String) -> Unit,
) {
    private sealed interface Access {
        data class Ready(val store: Store) : Access

        /**
         * No store to use, for [why]: by choice (`--no-store`, nothing is said) or because the store was tried and failed (said
         * once by [giveUp]); it is not tried again.
         */
        data class Without(val why: String) : Access
    }

    private var access: Access? = null

    private var failed = false

    /** The `ERROR` a store that failed adds to the run's verdicts (none otherwise): the exit code is 3 unless a result is a `FAIL`. */
    val trouble: List<Verdict> get() = listOfNotNull(Verdict.ERROR.takeIf { failed })

    /**
     * The accepted values of [plan]'s ratchets. A plan without one reads nothing. Where there is no store, the ratchets hold with
     * "no baseline yet", unless [strict] (a `--due` run, whose verdict goes to Toadie): then they are `UNMEASURED`. A store that
     * cannot answer makes them `UNMEASURED` in either case.
     */
    fun baselines(plan: Plan, strict: Boolean): Baselines {
        if (plan.ratchets.isEmpty()) return Baselines.NONE
        return when (val current = access()) {
            is Access.Ready -> try {
                Baselines.Known(current.store.baselines(plan.ratchets))
            } catch (e: StoreException) {
                Baselines.Unreadable(giveUp("${e.message}"))
            }
            is Access.Without -> if (strict) Baselines.Unreadable(current.why) else Baselines.NONE
        }
    }

    /**
     * Keeps [run] as a [kind] run, unless it has no result; says what was kept, or why nothing was. Answers what the store
     * recorded (with the scores the results had last time), or null when nothing was kept. A [Store] reports every failure as a
     * [StoreException] (`PostgresStore` wraps them all), and only that is caught here: `--due` now keeps BEFORE it tells Toadie, so
     * a store that threw anything else would cost Toadie its report. (Catching `Exception` here would be the robust form, but
     * detekt's `TooGenericExceptionCaught` is on and the repo does not suppress it.)
     */
    fun keep(run: Run, kind: RunKind): Recorded? {
        if (run.results.isEmpty()) return null
        return when (val current = access()) {
            is Access.Ready -> try {
                current.store.record(run, kind).also {
                    note("store: ${it.results} result(s) kept, ${it.baselines} baseline(s) set or advanced")
                }
            } catch (e: StoreException) {
                giveUp("${e.message}")
                null
            }
            is Access.Without -> null
        }
    }

    /**
     * When the newest kept [kind] run started, or null when the store holds none. Null for a store that failed too, but that one
     * has said so ([note]) and made [trouble] an `ERROR`: a caller that must not act on a store it could not read looks there.
     */
    fun newestRunStart(kind: RunKind): Instant? = withStore(true, null) { it.newestRunStart(kind) }

    /**
     * Remembers [pairs], the records 6.8 listed at [at] (M2-8); how many were. No pairs, no store (`--no-store`), or a store that
     * failed (the `store:` note says so) is 0, and an empty list never opens the store.
     */
    fun remember(pairs: List<KnownPair>, at: Instant): Int = withStore(pairs.isNotEmpty(), 0) { it.rememberPairs(pairs, at) }

    /**
     * The known pairs Toadie has given no row-level answer for since [cutoff] (never tried, or tried at it or earlier), the
     * longest-waiting first; none when the store is off or failed. Only a `--known-older-than` run asks.
     */
    fun stalePairs(cutoff: Instant): List<KnownPair> = withStore(true, emptyList()) { it.stalePairs(cutoff) }

    /**
     * Records that Toadie answered a row for each of [tried] at [at] and accepted one for each of [reported] (a subset of [tried]);
     * none and an unusable store change nothing.
     */
    fun mark(tried: List<PairKey>, reported: List<PairKey>, at: Instant) {
        withStore(tried.isNotEmpty(), 0) { it.markPairs(tried, reported, at) }
    }

    /** Forgets [keys] (6.9 said the pair no longer exists); how many were known, 0 when the store is off or failed. */
    fun forget(keys: List<PairKey>): Int = withStore(keys.isNotEmpty(), 0) { it.forgetPairs(keys) }

    /**
     * Runs [call] on the store when there is [something] to do and a store to do it on; [none] when there is not, or when the store
     * fails (a [StoreException] is the one note and the one `ERROR`, as everywhere in this class).
     */
    private fun <T> withStore(something: Boolean, none: T, call: (Store) -> T): T {
        if (!something) return none
        return when (val current = access()) {
            is Access.Ready -> try {
                call(current.store)
            } catch (e: StoreException) {
                giveUp("${e.message}")
                none
            }
            is Access.Without -> none
        }
    }

    /** The store, opened on first need (or the reason there is none: `--no-store`), and the same one from then on. */
    private fun access(): Access = access
        ?: (if (enabled) Access.Ready(stacks.store(url)) else Access.Without("the store is off (--no-store)")).also { access = it }

    /** Says [why] once, marks the store unusable for the rest of the run and returns [why]. */
    private fun giveUp(why: String): String {
        failed = true
        access = Access.Without(why)
        note("store: $why")
        return why
    }
}
