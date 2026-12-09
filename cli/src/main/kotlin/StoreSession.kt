package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunAttempt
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
 * [onFailure] hears the first failure's words (the attempt's trouble); the note says it too.
 *
 * @param enabled false for `--no-store`: nothing is read and nothing is kept, silently.
 */
internal class StoreSession(
    private val stacks: Stacks,
    private val url: StoreUrl,
    private val enabled: Boolean,
    private val note: (String) -> Unit,
    private val onFailure: (String) -> Unit,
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

    private var opened: Store? = null

    /** What the store said when it failed (the `store:` note's text), or null while it has not: the first failure of the run. */
    private var failure: String? = null

    /** The `ERROR` a store that failed adds to the run's verdicts (none otherwise): the exit code is 3 unless a result is a `FAIL`. */
    val trouble: List<Verdict> get() = listOfNotNull(Verdict.ERROR.takeIf { failure != null })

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
     * Runs [call] on the store when there is [something] to do and a store to do it on; [none] when there is not, or when the store
     * fails (a [StoreException] is the one note and the one `ERROR`, as everywhere in this class).
     */
    internal fun <T> withStore(something: Boolean, none: T, call: (Store) -> T): T {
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

    /**
     * Records [attempt], the run's one row in `run_attempts` (V5): after everything else, and even when the store failed during the
     * run (one try, bounded like every store call). It never changes the run: a failure here is one `store:` note, unless the store
     * had already failed and said so, and the exit code was settled before. Nothing is recorded for `--no-store`. A store that was
     * never needed is opened here.
     */
    fun recordAttempt(attempt: RunAttempt) {
        if (!enabled) return
        try {
            (opened ?: open()).recordAttempt(attempt)
        } catch (e: StoreException) {
            if (failure == null) note("store: ${e.message}")
        }
    }

    /** The store, opened on first need (or the reason there is none: `--no-store`), and the same one from then on. */
    private fun access(): Access = access
        ?: (if (enabled) Access.Ready(open()) else Access.Without("the store is off (--no-store)")).also { access = it }

    private fun open(): Store = stacks.store(url).also { opened = it }

    /** Says [why] once, marks the store unusable for the rest of the run and returns [why]. */
    private fun giveUp(why: String): String {
        failure = why
        onFailure(why)
        access = Access.Without(why)
        note("store: $why")
        return why
    }
}
