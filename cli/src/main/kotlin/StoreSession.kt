package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Plan
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.Verdict
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl

/**
 * One run's dealings with the history store (DESIGN.md §4.2 component 6, §11): it reads the baselines the plan's ratchets are
 * judged against, and keeps the run. The store is opened on first need, never earlier: a run whose plan has no ratchet and
 * whose results are empty (an hourly `--due` with nothing due) never opens it. Trouble never stops a run: it is one `store:` note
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

    private fun access(): Access = access ?: open().also { access = it }

    private fun open(): Access =
        if (enabled) Access.Ready(stacks.store(url)) else Access.Without("the store is off (--no-store)")

    /** Says [why] once, marks the store unusable for the rest of the run and returns [why]. */
    private fun giveUp(why: String): String {
        failed = true
        access = Access.Without(why)
        note("store: $why")
        return why
    }
}
