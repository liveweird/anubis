package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.toadie.ToadieException
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What `anubis run --due` and `anubis run --all` leave in the store's `run_attempts` (V5, 0.26.0): one row per run that uses the store,
 * with the exit code the command returns, however it ended. In-process Toadie and store; no test opens a real one.
 */
class AttemptsRunTest {
    private val tmp: Path = Files.createTempDirectory("anubis-attempts-run")

    @AfterTest
    fun `remove the temporary directory`() {
        tmp.toFile().deleteRecursively()
    }

    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext) =
            CheckOutcome(listOf(Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)))
    }

    /** A check that cannot measure: its result is an `ERROR`, whatever else the run does. */
    private class BrokenCheck : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext) = CheckOutcome.failed("cannot read the repo")
    }

    private val names = Pack(
        PackId("names.v1"), "naming", PackStatus.AVAILABLE, listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(9.0))),
    )

    /** Toadie: the due items per pack, failing as a whole ([down]) or answering every row with [answer]. */
    private class StubToadie(
        val due: List<DueItem> = emptyList(),
        val down: String? = null,
        val answer: RowStatus = RowStatus.ACCEPTED,
        val crash: String? = null,
    ) : Toadie {
        override fun due(checkId: PackId, limit: Int): List<DueItem> {
            down?.let { throw ToadieException(it) }
            return due
        }

        override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
            crash?.let { error(it) }
            return rows.mapIndexed { index, _ -> RowOutcome(index, answer, null) }
        }
    }

    /** A store that keeps what it is given and fails the calls a test names; its attempts are in [attempts]. */
    private class AttemptStore(private val inner: Store = KeepingStore()) : Store by inner {
        val attempts = mutableListOf<RunAttempt>()
        var keepFailure: String? = null
        var newestFailure: String? = null
        var attemptFailures = 0
        var newest: Instant? = null

        override fun record(run: Run, kind: RunKind): Recorded {
            keepFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            return inner.record(run, kind)
        }

        override fun newestRunStart(kind: RunKind): Instant? {
            newestFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            return newest
        }

        override fun recordAttempt(attempt: RunAttempt) {
            if (attemptFailures > 0) {
                attemptFailures--
                throw StoreException("the store could not record the attempt: refused", IllegalStateException("refused"))
            }
            attempts += attempt
        }
    }

    private val now = Instant.parse("2026-12-08T12:00:00Z")
    private val short = "https://github.com/liveweird/abc"
    private val long = "https://github.com/liveweird/abcdefghijkl"
    private var toadie = StubToadie()
    private val store = AttemptStore()
    private var catalog: () -> Catalog = { Catalog(listOf(names), listOf(NameLength())) }
    private var stores = 0
    private var toadieKeyProblem: String? = null

    private fun environment() = Environment(
        catalog = { catalog() },
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        newRunId = { RunId("attempt-run") },
        stacks = Stacks(
            toadie = { _, _ -> toadieKeyProblem?.let { throw IllegalArgumentException(it) } ?: toadie },
            store = {
                stores++
                store
            },
        ),
        workspace = { Workspace { error("no workspace in these tests") } },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, environment())
        return Result(code, out.toString(), err.toString())
    }

    private fun due(vararg repos: String) = repos.mapIndexed { index, repo ->
        DueItem("ADR-1", DueEntity(21L + index, "service", repo.substringAfterLast('/'), repo), "UNKNOWN")
    }

    private fun targets(vararg urls: String): String = tmp.resolve("targets.yaml").also {
        it.writeText("repos:\n" + urls.joinToString("") { url -> "  - { url: $url }\n" })
    }.toString()

    private fun attempt() = store.attempts.single()

    @Test
    fun `a due run that kept its run records one attempt with its exit code, results and run`() {
        toadie = StubToadie(due(short))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            RunAttempt(RunKind.DUE, now, now, ExitCode.OK, 1, "attempt-run", null),
            attempt(),
        )
    }

    @Test
    fun `a due run with nothing due records that, and no run`() {
        val result = anubis("run", "--due")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(RunAttempt(RunKind.DUE, now, now, ExitCode.OK, 0, null, "nothing due"), attempt())
    }

    @Test
    fun `a due run that FAILs records exit 1 and no note, the run kept`() {
        toadie = StubToadie(due(long))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertEquals(RunAttempt(RunKind.DUE, now, now, ExitCode.FAIL, 1, "attempt-run", null), attempt())
    }

    @Test
    fun `a Toadie that cannot answer is exit 3 with its note, and the attempt is recorded all the same`() {
        toadie = StubToadie(down = "Toadie did not answer")
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(RunAttempt(RunKind.DUE, now, now, ExitCode.ERROR, 0, null, "toadie: names.v1: Toadie did not answer", true), attempt())
    }

    @Test
    fun `a row Toadie refuses is exit 3 and the attempt says what Toadie said`() {
        toadie = StubToadie(due(short), answer = RowStatus.INVALID)
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        val recorded = attempt()
        assertEquals(ExitCode.ERROR, recorded.exitCode)
        assertEquals("attempt-run", recorded.runId)
        assertTrue(recorded.note.orEmpty().startsWith("toadie: ADR-1 names.v1 entity 21: refused, INVALID"), "${recorded.note}")
    }

    @Test
    fun `a store that cannot keep the run is exit 3, and the attempt is still tried and recorded, with no run`() {
        toadie = StubToadie(due(short))
        store.keepFailure = "the store at jdbc:postgresql://anubis-store:5432/anubis could not keep the run: refused"
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        val recorded = attempt()
        assertEquals(ExitCode.ERROR, recorded.exitCode)
        assertNull(recorded.runId)
        assertEquals(1, recorded.results)
        assertEquals("store: ${store.keepFailure}", recorded.note)
        // The failure is said once, as it always was; the attempt added no line.
        assertEquals(1, result.err.lines().count { it.startsWith("anubis: store:") }, result.err)
    }

    @Test
    fun `a store that fails the attempt as well adds nothing, the same output and the same exit code`() {
        toadie = StubToadie(due(short))
        store.keepFailure = "the store could not keep the run: refused"
        store.attemptFailures = 1
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(emptyList(), store.attempts)
        assertEquals(1, result.err.lines().count { it.startsWith("anubis: store:") }, result.err)
    }

    @Test
    fun `an attempt the store refuses on a healthy run is one store line, and the exit code is the run's`() {
        toadie = StubToadie(due(short))
        store.attemptFailures = 1
        val result = anubis("run", "--due")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertTrue(result.err.endsWith("anubis: store: the store could not record the attempt: refused\n"), result.err)
        assertEquals(emptyList(), store.attempts)
    }

    @Test
    fun `a sweep records its run, its results and its kind`() {
        val result = anubis("run", "--all", "--targets", targets(short, long))
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertEquals(RunAttempt(RunKind.SWEEP, now, now, ExitCode.FAIL, 2, "attempt-run", null), attempt())
    }

    @Test
    fun `a sweep that is not due yet records that it was skipped, how old the last one is, in hours or minutes`() {
        store.newest = now.minus(Duration.ofMinutes(3 * 60 + 5))
        val hours = anubis("run", "--all", "--since-last", "24", "--targets", targets(short))
        assertEquals(ExitCode.OK, hours.code, hours.err)
        val note = "sweep skipped: the last kept sweep is 3 h old"
        val skipped = RunAttempt(RunKind.SWEEP, now, now, ExitCode.OK, 0, null, note, sweepHours = 24)
        assertEquals(skipped, attempt())

        store.attempts.clear()
        store.newest = now.minus(Duration.ofMinutes(40))
        anubis("run", "--all", "--since-last", "24", "--targets", targets(short))
        assertEquals("sweep skipped: the last kept sweep is 40 min old", attempt().note)
    }

    @Test
    fun `a sweep that is due is made and recorded as a kept run`() {
        store.newest = now.minus(Duration.ofHours(25))
        val result = anubis("run", "--all", "--since-last", "24", "--targets", targets(short))
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(RunAttempt(RunKind.SWEEP, now, now, ExitCode.OK, 1, "attempt-run", null, sweepHours = 24), attempt())
    }

    @Test
    fun `a store that cannot say when the last sweep was is exit 3, and the attempt is recorded with the store's words`() {
        val storeNote = "store: the store could not read the newest run: refused"
        store.newestFailure = "the store could not read the newest run: refused"
        val result = anubis("run", "--all", "--since-last", "24", "--targets", targets(short))
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            RunAttempt(RunKind.SWEEP, now, now, ExitCode.ERROR, 0, null, storeNote, true, 24),
            attempt(),
        )
    }

    @Test
    fun `a long note is cut to 200 characters on one line`() {
        store.keepFailure = "the store could not keep the run:\n" + "x".repeat(400)
        toadie = StubToadie(due(short))
        anubis("run", "--due")
        val note = attempt().note.orEmpty()
        assertEquals(200, note.length)
        assertTrue(note.startsWith("store: the store could not keep the run: xxx") && note.endsWith("…"), note)
    }

    @Test
    fun `a run that stops with an error before it can say anything records exit 3 and why, then fails as before`() {
        toadie = StubToadie(due(short))
        toadieKeyProblem = "there is no Toadie report key file at /keys/toadie"
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertTrue(result.err.contains("anubis: there is no Toadie report key file at /keys/toadie"), result.err)
        val note = "there is no Toadie report key file at /keys/toadie"
        assertEquals(RunAttempt(RunKind.DUE, now, now, ExitCode.ERROR, 0, null, note, true), attempt())
    }

    @Test
    fun `a crash records exit 3 with the kind of crash, never its message`() {
        catalog = { error("secret detail") }
        val result = anubis("run", "--all", "--targets", targets(short))
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(RunAttempt(RunKind.SWEEP, now, now, ExitCode.ERROR, 0, null, "internal error: IllegalStateException", true), attempt())
    }

    @Test
    fun `a failure that says nothing is exit 3 with no note`() {
        catalog = { throw com.github.ajalt.clikt.core.CliktError(statusCode = ExitCode.ERROR) }
        val result = anubis("run", "--all", "--targets", targets(short))
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(RunAttempt(RunKind.SWEEP, now, now, ExitCode.ERROR, 0, null, null, true), attempt())
    }

    @Test
    fun `a crash is recorded through the run's own store, never a default one, and a failure to record does not hide the crash`() {
        catalog = { error("secret detail") }
        anubis("run", "--all", "--targets", targets(short))
        assertEquals(1, stores, "the run's own stacks built the store")
        assertEquals(1, store.attempts.size)

        // A store that cannot even be built: the crash it was recording is the one that goes on, with the failure suppressed.
        val broken = environment().let { good ->
            Environment(
                catalog = { error("the crash") },
                runtime = good.runtime,
                clock = good.clock,
                newRunId = good.newRunId,
                stacks = Stacks(toadie = { _, _ -> toadie }, store = { throw IllegalStateException("no store") }),
                workspace = good.workspace,
            )
        }
        val err = StringBuilder()
        val code = run(listOf("run", "--all", "--targets", targets(short)), StringBuilder(), err, broken)
        assertEquals(ExitCode.ERROR, code, err.toString())
        assertTrue("the crash" in err, err.toString())
        assertFalse("no store" in err, "the failure to record is suppressed, not the crash's message: $err")
        assertEquals(1, store.attempts.size, "nothing more was recorded")
    }

    @Test
    fun `a crash after the run was kept records the kept run and its results`() {
        toadie = StubToadie(due(short), crash = "the report crashed")
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        val note = "internal error: IllegalStateException"
        assertEquals(RunAttempt(RunKind.DUE, now, now, ExitCode.ERROR, 1, "attempt-run", note, true), attempt())
    }

    @Test
    fun `a check that could not measure is trouble, even in a run that FAILs elsewhere`() {
        catalog = { Catalog(listOf(names), listOf(BrokenCheck())) }
        val result = anubis("run", "--all", "--targets", targets(short, long))
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(true, attempt().trouble)
        assertEquals("check error: names.v1/name-length: cannot read the repo", attempt().note)
    }

    @Test
    fun `a FAIL whose report Toadie refused is exit 1 and an attempt with trouble, the refusal's line its note`() {
        toadie = StubToadie(due(long), answer = RowStatus.INVALID)
        val result = anubis("run", "--due")
        assertEquals(ExitCode.FAIL, result.code, result.err)
        val recorded = attempt()
        assertEquals(true, recorded.trouble)
        assertTrue(recorded.note.orEmpty().startsWith("toadie: ADR-1 names.v1 entity 21: refused, INVALID"), "${recorded.note}")
    }

    @Test
    fun `a healthy run has no trouble, and a FAIL alone is none`() {
        toadie = StubToadie(due(long))
        anubis("run", "--due")
        assertEquals(false, attempt().trouble)
    }

    @Test
    fun `the trouble that comes first in time is the note, a store failure before a Toadie refusal`() {
        toadie = StubToadie(due(short), answer = RowStatus.INVALID)
        store.keepFailure = "the store could not keep the run: refused"
        anubis("run", "--due")
        assertEquals("store: the store could not keep the run: refused", attempt().note)
    }

    @Test
    fun `a run whose only trouble is a check that could not measure says which, short`() {
        catalog = { Catalog(listOf(names), listOf(BrokenCheck())) }
        val result = anubis("run", "--all", "--targets", targets(short))
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("check error: names.v1/name-length: cannot read the repo", attempt().note)
        assertEquals(true, attempt().trouble)

        store.attempts.clear()
        toadie = StubToadie(due(short))
        anubis("run", "--due")
        assertEquals("check error: names.v1/name-length: cannot read the repo", attempt().note)
    }

    @Test
    fun `a due run records the sweep setting it is given, and a sweep the hours it was asked for`() {
        toadie = StubToadie(due(short))
        anubis("run", "--due", "--sweep-hours", "48", "--interval-seconds", "10800")
        assertEquals(48, attempt().sweepHours)
        assertEquals(10_800, attempt().intervalSeconds)
        store.attempts.clear()
        anubis("run", "--due", "--sweep-hours", "off")
        assertEquals(RunAttempt.SWEEP_OFF, attempt().sweepHours)
        store.attempts.clear()
        anubis("run", "--due")
        assertNull(attempt().sweepHours)
        assertNull(attempt().intervalSeconds)
        store.attempts.clear()
        anubis("run", "--all", "--targets", targets(short))
        assertNull(attempt().sweepHours, "a sweep that is not asked --since-last has no setting")
    }

    @Test
    fun `the sweep setting is off or hours, and goes with --due`() {
        listOf("0", "soon", "-3").forEach {
            assertEquals(ExitCode.USAGE, anubis("run", "--due", "--sweep-hours", it).code, it)
        }
        listOf("0", "often", "-3").forEach {
            assertEquals(ExitCode.USAGE, anubis("run", "--due", "--interval-seconds", it).code, it)
        }
        assertEquals(ExitCode.USAGE, anubis("run", "--all", "--interval-seconds", "60", "--targets", targets(short)).code)
        val without = anubis("run", "--all", "--sweep-hours", "24", "--targets", targets(short))
        assertEquals(ExitCode.USAGE, without.code, without.err)
        assertTrue(without.err.contains("--sweep-hours goes with --due"), without.err)
        assertEquals(emptyList(), store.attempts)
    }

    @Test
    fun `a wrong command line is the caller's mistake, not an attempt`() {
        val unknown = anubis("run", "--due", "--pack", "nope.v9")
        assertEquals(ExitCode.USAGE, unknown.code, unknown.err)
        val badTargets = anubis("run", "--all", "--targets", tmp.resolve("missing.yaml").toString())
        assertEquals(ExitCode.USAGE, badTargets.code, badTargets.err)
        assertEquals(emptyList(), store.attempts)
        assertEquals(0, stores)
    }

    @Test
    fun `a local run and a run without the store record nothing and never build the store`() {
        anubis("run", "--repo", short, "--pack", "names.v1")
        toadie = StubToadie(due(short))
        anubis("run", "--due", "--no-store")
        anubis("run", "--all", "--no-store", "--targets", targets(short))
        assertEquals(emptyList(), store.attempts)
        assertEquals(0, stores)
    }
}
