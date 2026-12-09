package ch.nokillswit.anubis.cli

import ch.nokillswit.anubis.engine.Catalog
import ch.nokillswit.anubis.engine.CheckRuntime
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Bound
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.Retention
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.store.StoredBaseline
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.workspace.GitWorkspace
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
import kotlin.test.assertTrue

/**
 * `anubis run` and the history store (M3-1, DESIGN.md §4.2 component 6, §11): which runs are kept, where baselines are read, and
 * what a missing or failing store does to a run. The store here is an in-process stub: no test opens a real one.
 */
class StoreRunTest {
    private val tmp: Path = Files.createTempDirectory("anubis-store-run")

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

    private val measurement = MeasurementRef(CheckId("name-length"), "chars")

    private fun pack(id: String, bound: Bound) = Pack(
        PackId(id), "naming", PackStatus.AVAILABLE, listOf(CheckId("name-length")), listOf(Threshold(measurement, bound)),
    )

    /** The order things happened in, across Toadie and the store. */
    private val events = mutableListOf<String>()

    private class StubToadie(private val events: MutableList<String>, val due: Map<String, List<DueItem>> = emptyMap()) : Toadie {
        val reports = mutableListOf<List<ResultRow>>()

        override fun due(checkId: PackId, limit: Int): List<DueItem> = due[checkId.value].orEmpty()

        override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
            events += "toadie.report"
            reports += rows
            return rows.mapIndexed { index, _ -> RowOutcome(index, RowStatus.ACCEPTED, null) }
        }
    }

    /** The store as the CLI sees it: baselines it answers (or fails with), and every run it was asked to keep. */
    private class StubStore(
        private val events: MutableList<String>,
        private val accepted: Map<BaselineKey, Double> = emptyMap(),
        private val readFailure: String? = null,
        private val keepFailure: String? = null,
        private val previous: Map<Pair<String, PackId>, Int> = emptyMap(),
    ) : Store {
        val reads = mutableListOf<Set<BaselineKey>>()

        /** When the newest run of each kind started, what [newestRunStart] answers, or fails with [startFailure]. */
        val starts = mutableMapOf<RunKind, Instant>()
        var startFailure: String? = null
        val startsAsked = mutableListOf<RunKind>()
        val kept = mutableListOf<Pair<Run, RunKind>>()

        override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> {
            events += "store.baselines"
            reads += keys
            readFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            return accepted.filterKeys { it in keys }
        }

        override fun record(run: Run, kind: RunKind): Recorded {
            events += "store.record"
            keepFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            kept += run to kind
            return Recorded(run.results.size, 1, previous)
        }

        override fun newestRunStart(kind: RunKind): Instant? {
            events += "store.newestRunStart"
            startsAsked += kind
            startFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            return starts[kind]
        }

        override fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline> = emptyList()

        override fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome = AcceptanceOutcome.Refused("not here")

        val pairs = KnownPairsMemory()

        override fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int = this.pairs.remember(pairs, at)

        override fun stalePairs(cutoff: Instant): List<KnownPair> = pairs.stale(cutoff)

        override fun markPairs(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int =
            pairs.mark(tried, reported, at)

        override fun forgetPairs(keys: Collection<PairKey>): Int = pairs.forget(keys)

        override val retention: Retention get() = error("a run prunes nothing")

        /** The attempts recorded, in order; [attemptFailure] makes a record fail as a store that cannot answer does. */
        val attempts = mutableListOf<RunAttempt>()
        var attemptFailure: String? = null

        override fun recordAttempt(attempt: RunAttempt) {
            attemptFailure?.let { throw StoreException(it, IllegalStateException(it)) }
            attempts += attempt
        }
    }

    private var toadie = StubToadie(events)

    /** What the store factory answers: a stub that knows no baseline and keeps what it is given, until a test makes another. */
    private var store: Store = StubStore(events)
    private val factoryCalls = mutableListOf<StoreUrl>()

    /** The places the environment names (`ANUBIS_*`); the built-in ones until a test sets others. */
    private var places = Places.DEFAULT

    /** What Toadie's factory was asked for: the URL and the key file, in order. */
    private val toadieAsked = mutableListOf<Pair<String, Path>>()

    private val environment = Environment(
        catalog = Catalog(
            listOf(pack("names.v1", Bound.AtMost(5.0)), pack("ratchet.v1", Bound.Ratchet)),
            listOf(NameLength()),
        ),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-07T18:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("store-run") },
        stacks = Stacks(
            toadie = { url, keyFile ->
                toadieAsked += url to keyFile
                toadie
            },
            store = { url ->
                factoryCalls += url
                store
            },
            places = { places },
        ),
        workspace = { Workspace { error("no workspace in these tests") } },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String, env: Environment = environment): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, env)
        return Result(code, out.toString(), err.toString())
    }

    private fun key(repo: String, pack: String = "ratchet.v1") = BaselineKey(RepoRef.of(repo).address, PackId(pack), measurement)

    private fun item(rule: String, id: Long, repository: String) =
        DueItem(rule, DueEntity(id, "service", repository.substringAfterLast('/'), repository), "UNKNOWN")

    private val abc = "https://github.com/liveweird/abc"
    private val toadieRepo = "https://github.com/liveweird/toadie"

    private fun targets(vararg urls: String): String = tmp.resolve("targets.yaml").also {
        it.writeText("repos:\n" + urls.joinToString("") { url -> "  - { url: $url }\n" })
    }.toString()

    private fun stub(
        accepted: Map<BaselineKey, Double> = emptyMap(),
        read: String? = null,
        keep: String? = null,
        previous: Map<Pair<String, PackId>, Int> = emptyMap(),
    ) = StubStore(events, accepted, read, keep, previous).also { store = it }

    /** A stub that knows when the newest run of each kind started, or cannot say ([failure]). */
    private fun stubWithRuns(starts: Map<RunKind, Instant> = emptyMap(), failure: String? = null) =
        stub().also {
            it.starts += starts
            it.startFailure = failure
        }

    /** The `message` of every row Toadie was sent, in order. */
    private fun messages() = toadie.reports.flatten().map { it.message.orEmpty() }

    private val sweepNote = "anubis: sweeping 2 repo(s) with names.v1, ratchet.v1; nothing goes to Toadie\n"

    @Test
    fun `a reachable store judges the ratchets against its baselines and keeps a sweep, after the report`() {
        val stub = stub(accepted = mapOf(key(abc) to 4.0))
        val result = anubis("run", "--all", "--targets", targets(abc, "https://github.com/liveweird/xy"))
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(sweepNote + "anubis: store: 4 result(s) kept, 1 baseline(s) set or advanced\n", result.err)
        assertTrue(result.out.contains("HOLDS       name-length.chars ratchet  value 3, baseline 4, margin 1\n"), result.out)
        assertTrue(result.out.contains("HOLDS       name-length.chars ratchet  value 2, no baseline yet\n"), result.out)
        assertEquals(setOf(key(abc), key("https://github.com/liveweird/xy")), stub.reads.single())
        val (kept, kind) = stub.kept.single()
        assertEquals(RunKind.SWEEP, kind)
        assertEquals(RunId("store-run"), kept.id)
        assertEquals(4, kept.results.size)
        assertEquals(listOf("store.baselines", "store.record"), events)
        assertEquals(listOf(StoreUrl.DEFAULT), factoryCalls)
    }

    @Test
    fun `a ratchet that breaks its baseline fails the sweep, and the run is kept all the same`() {
        val stub = stub(accepted = mapOf(key(abc) to 2.0))
        val result = anubis("run", "--all", "--targets", targets(abc, "https://github.com/liveweird/xy"))
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertTrue(result.out.contains("BREAKS      name-length.chars ratchet  value 3, baseline 2, margin -1\n"), result.out)
        assertEquals(1, stub.kept.size)
    }

    private val now = Instant.parse("2026-12-07T18:00:00Z")

    private val sweepLine = "anubis: sweeping 1 repo(s) with names.v1, ratchet.v1; nothing goes to Toadie\n"

    private fun sinceLast(hours: String = "24") = anubis("run", "--all", "--since-last", hours, "--targets", targets(abc))

    @Test
    fun `--since-last sweeps when no sweep was kept, or the newest started HOURS or more ago, whichever kind kept the last run`() {
        // Nothing kept yet: the sweep runs, and the store is asked before anything else.
        val none = stubWithRuns()
        val first = sinceLast()
        assertEquals(ExitCode.OK, first.code, first.err)
        assertEquals(sweepLine + "anubis: store: 2 result(s) kept, 1 baseline(s) set or advanced\n", first.err)
        assertEquals(listOf(RunKind.SWEEP), none.startsAsked)
        assertEquals(listOf("store.newestRunStart", "store.baselines", "store.record"), events)
        assertEquals(RunKind.SWEEP, none.kept.single().second)

        // Exactly HOURS ago is due (the bound is "HOURS or more"), and so is longer; a due run kept a minute ago does not count.
        listOf("PT24H", "PT30H").forEach { age ->
            val old = stubWithRuns(mapOf(RunKind.SWEEP to now.minus(Duration.parse(age)), RunKind.DUE to now.minusSeconds(60)))
            assertEquals(ExitCode.OK, sinceLast().code, age)
            assertEquals(1, old.kept.size, age)
        }
        val other = stubWithRuns(mapOf(RunKind.SWEEP to now.minusSeconds(61 * 60)))
        assertEquals(ExitCode.OK, sinceLast("1").code)
        assertEquals(1, other.kept.size)
    }

    @Test
    fun `--since-last skips a sweep kept under HOURS ago with one line, exit 0, and fetches and keeps nothing`() {
        val recent = Instant.parse("2026-12-06T19:00:00Z")
        val stub = stubWithRuns(mapOf(RunKind.SWEEP to recent))
        val skipped = sinceLast()
        assertEquals(ExitCode.OK, skipped.code, skipped.err)
        assertEquals("", skipped.out)
        assertEquals("anubis: sweep: the last kept sweep started 2026-12-06T19:00:00Z, under 24 hours ago; skipped\n", skipped.err)
        assertEquals(listOf("store.newestRunStart"), events)
        assertEquals(emptyList(), stub.kept)
        assertEquals(emptyList(), stub.reads)
        assertEquals(emptyList(), toadieAsked)

        // One second short of HOURS is still too soon; the hours are the ones asked for.
        stubWithRuns(mapOf(RunKind.SWEEP to now.minusSeconds(3599)))
        assertEquals("anubis: sweep: the last kept sweep started 2026-12-07T17:00:01Z, under 1 hours ago; skipped\n", sinceLast("1").err)
    }

    @Test
    fun `a skipped sweep builds no catalog, so it needs no token`() {
        stubWithRuns(mapOf(RunKind.SWEEP to now.minusSeconds(60)))
        var built = false
        val env = Environment(
            catalog = { _ -> built = true; error("the catalog must not be built") },
            runtime = environment.runtime,
            clock = environment.clock,
            newRunId = environment.newRunId,
            stacks = environment.stacks,
            workspace = environment.workspace,
        )
        val result = anubis("run", "--all", "--since-last", "24", env = env)
        assertEquals(ExitCode.OK, result.code, result.err)
        assertTrue(!built)
    }

    @Test
    fun `--since-last with a store that cannot answer is a note and an ERROR, and no sweep is made blind`() {
        val why = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not read the newest run: connection refused"
        val stub = stubWithRuns(failure = why)
        val result = sinceLast()
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("", result.out)
        assertEquals("anubis: store: $why\n", result.err)
        assertEquals(emptyList(), stub.kept)
        assertEquals(listOf("store.newestRunStart"), events)
    }

    @Test
    fun `--no-store reads and keeps nothing, never builds the store and says nothing about it`() {
        val stub = stub(accepted = mapOf(key(abc) to 1.0), previous = mapOf(RepoRef.of(abc).address to PackId("ratchet.v1") to 50))
        val sweep = anubis("run", "--all", "--no-store", "--targets", targets(abc, "https://github.com/liveweird/xy"))
        assertEquals(ExitCode.OK, sweep.code, sweep.err)
        assertEquals(sweepNote, sweep.err)
        assertTrue(sweep.out.contains("value 3, no baseline yet"), sweep.out)

        // A --due run judges its ratchets UNMEASURED without a store: what Toadie is told must not rest on a guess.
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        val due = anubis("run", "--due", "--no-store")
        assertEquals(ExitCode.ERROR, due.code, due.err)
        assertEquals("anubis: toadie: 1 result(s) stored\n", due.err)
        assertTrue(due.out.contains("UNMEASURED  name-length.chars ratchet  (no baseline: the store is off (--no-store))\n"), due.out)
        assertEquals(1, toadie.reports.single().size)
        // Without the store there is nothing to compare with: no change in the message.
        assertTrue(messages().none { "since last" in it }, "${messages()}")

        anubis("run", "--repo", abc, "--pack", "ratchet.v1", "--no-store")
        assertEquals(emptyList(), factoryCalls)
        assertEquals(emptyList(), stub.reads)
        assertEquals(emptyList(), stub.kept)
    }

    @Test
    fun `--due keeps the run as a due run first, then reports to Toadie with each score's change`() {
        val address = RepoRef.of(abc).address
        val stub = stub(
            accepted = mapOf(key(abc) to 3.0),
            previous = mapOf(address to PackId("names.v1") to 90, address to PackId("other.v1") to 10),
        )
        toadie = StubToadie(
            events,
            mapOf("names.v1" to listOf(item("ADR-1", 21, abc)), "ratchet.v1" to listOf(item("ADR-2", 21, abc))),
        )
        val result = anubis("run", "--due", "--pack", "names.v1", "--pack", "ratchet.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            "anubis: store: 2 result(s) kept, 1 baseline(s) set or advanced\nanubis: toadie: 2 result(s) stored\n${pairs(2)}",
            result.err,
        )
        assertTrue(result.out.contains("HOLDS       name-length.chars ratchet  value 3, baseline 3, margin 0\n"), result.out)
        assertEquals(listOf("store.baselines", "store.record", "toadie.report"), events)
        assertEquals(RunKind.DUE, stub.kept.single().second)
        // names.v1 had 90 and now has 100; ratchet.v1 has no earlier result, and other.v1 was not part of this run.
        assertEquals(
            listOf("score 100 (+10 since last) · all 1 thresholds hold", "score 100 · all 1 thresholds hold"),
            messages(),
        )
    }

    @Test
    fun `a store that cannot keep the run is a note and an ERROR, and Toadie has its rows`() {
        val address = RepoRef.of(abc).address
        stub(
            keep = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not keep the run: connection refused",
            previous = mapOf(address to PackId("names.v1") to 90),
        )
        toadie = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due", "--pack", "names.v1")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            "anubis: store: the store at jdbc:postgresql://127.0.0.1:5441/anubis could not keep the run: connection refused\n" +
                "anubis: toadie: 1 result(s) stored\n",
            result.err,
        )
        assertEquals(1, toadie.reports.single().size)
        // The store failed, so Toadie has its row, without the change.
        assertEquals(listOf("score 100 · all 1 thresholds hold"), messages())
        assertEquals(listOf("store.record", "toadie.report"), events)

        // A FAIL outranks the store's ERROR, as everywhere.
        toadie = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 22, toadieRepo))))
        assertEquals(ExitCode.FAIL, anubis("run", "--due", "--pack", "names.v1").code)

        // A sweep too: every verdict passes, the exit code is the store's.
        assertEquals(ExitCode.ERROR, anubis("run", "--all", "--targets", targets(abc)).code)
    }

    /** The `evidenceUrl` of every row Toadie was sent, in order. */
    private fun links() = toadie.reports.flatten().map { it.evidenceUrl }

    private fun dueNames() = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 21, abc), item("ADR-2", 21, abc))))

    /** The one `known pairs:` line of a `--due` run that remembered [remembered] pairs and forgot none. */
    private fun pairs(remembered: Int) = "anubis: known pairs: $remembered remembered, 0 forgotten\n"

    private val keptNote = "anubis: store: 2 result(s) kept, 1 baseline(s) set or advanced\n"
    private val oneKeptNote = "anubis: store: 1 result(s) kept, 1 baseline(s) set or advanced\n"

    private val refusal =
        "the report URL must be https://host.name[:port], a DNS name with a dot, without credentials, path, query or fragment"

    @Test
    fun `--due with a report URL and a kept run sends each row's link, built from the run's id`() {
        stub()
        toadie = StubToadie(
            events,
            mapOf("names.v1" to listOf(item("ADR-1", 21, abc)), "ratchet.v1" to listOf(item("ADR-2", 21, abc))),
        )
        val result = anubis("run", "--due", "--pack", "names.v1", "--pack", "ratchet.v1", "--report-url", "https://anubis.localhost:8091/")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("${keptNote}anubis: toadie: 2 result(s) stored\n${pairs(2)}", result.err)
        assertEquals(
            listOf(
                "https://anubis.localhost:8091/runs/store-run#abc/names.v1",
                "https://anubis.localhost:8091/runs/store-run#abc/ratchet.v1",
            ),
            links(),
        )
    }

    @Test
    fun `without a kept run there are no links, whether the store failed or is off, and no note about links`() {
        val url = "https://anubis.localhost:8091"
        stub(keep = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not keep the run: connection refused")
        toadie = dueNames()
        val failed = anubis("run", "--due", "--pack", "names.v1", "--report-url", url)
        assertEquals(ExitCode.ERROR, failed.code, failed.err)
        assertTrue("report:" !in failed.err, failed.err)
        assertEquals(listOf(null, null), links())

        toadie = dueNames()
        val off = anubis("run", "--due", "--pack", "names.v1", "--no-store", "--report-url", url)
        assertEquals(ExitCode.OK, off.code, off.err)
        assertEquals(listOf(null, null), links())
    }

    @Test
    fun `without a report URL links are off and silent, the environment's gives links, and the flag wins`() {
        stub()
        toadie = dueNames()
        val result = anubis("run", "--due", "--pack", "names.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("${oneKeptNote}anubis: toadie: 2 result(s) stored\n${pairs(2)}", result.err)
        assertEquals(listOf(null, null), links())
        assertEquals(null, Places.DEFAULT.reportUrl)

        places = Places.DEFAULT.copy(reportUrl = "https://env.example.com")
        toadie = dueNames()
        assertEquals(ExitCode.OK, anubis("run", "--due", "--pack", "names.v1").code)
        assertEquals(List(2) { "https://env.example.com/runs/store-run#abc/names.v1" }, links())

        toadie = dueNames()
        assertEquals(ExitCode.OK, anubis("run", "--due", "--pack", "names.v1", "--report-url", "https://flag.example.com").code)
        assertEquals(List(2) { "https://flag.example.com/runs/store-run#abc/names.v1" }, links())
    }

    @Test
    fun `a report URL that is wrong is one report note and an ERROR, never repeated, and the rows go without links`() {
        stub()
        toadie = dueNames()
        val url = "http://user:hunter2@anubis.localhost:8091"
        val result = anubis("run", "--due", "--pack", "names.v1", "--report-url", url)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("${oneKeptNote}anubis: report: $refusal\nanubis: toadie: 2 result(s) stored\n${pairs(2)}", result.err)
        assertTrue("hunter2" !in result.err, result.err)
        assertEquals(listOf(null, null), links())

        // A FAIL outranks it, as everywhere.
        toadie = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 22, toadieRepo))))
        assertEquals(ExitCode.FAIL, anubis("run", "--due", "--pack", "names.v1", "--report-url", url).code)
    }

    @Test
    fun `a report URL that is wrong is a note and an ERROR even when the run was not kept, so a mistyped URL is found at once`() {
        stub()
        toadie = dueNames()
        val unkept = anubis("run", "--due", "--pack", "names.v1", "--no-store", "--report-url", "https://anubis.8091")

        assertEquals(ExitCode.ERROR, unkept.code, unkept.err)
        assertTrue("anubis: report: $refusal\n" in unkept.err, unkept.err)
        assertEquals(listOf(null, null), links())
    }

    @Test
    fun `only a reporting --due run looks at the report URL`() {
        stub()
        toadie = dueNames()
        val dry = anubis("run", "--due", "--pack", "names.v1", "--no-report-to-toadie", "--report-url", "not a url")
        assertEquals(ExitCode.OK, dry.code, dry.err)
        assertTrue("report:" !in dry.err, dry.err)
        toadie = StubToadie(events)
        assertEquals(ExitCode.OK, anubis("run", "--due", "--report-url", "not a url").code)
        assertEquals(ExitCode.OK, anubis("run", "--all", "--targets", targets(abc), "--report-url", "not a url").code)
        assertEquals(ExitCode.OK, anubis("run", "--repo", abc, "--pack", "names.v1", "--report-url", "not a url").code)
    }

    @Test
    fun `the environment's places are used without a flag, and each flag wins`() {
        stub()
        val keyFile = tmp.resolve("env.key")
        places = Places.DEFAULT.copy(
            toadieUrl = "http://toadie-app:8081",
            toadieKeyFile = keyFile,
            storeUrl = StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis"),
        )
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        assertEquals(ExitCode.OK, anubis("run", "--due", "--pack", "ratchet.v1").code)
        assertEquals(listOf("http://toadie-app:8081" to keyFile), toadieAsked)
        assertEquals(listOf(StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis")), factoryCalls)

        toadieAsked.clear()
        factoryCalls.clear()
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        val flagged = anubis(
            "run", "--due", "--pack", "ratchet.v1", "--toadie-url", "http://localhost:18081", "--toadie-key-file", "/keys/flag.key",
            "--store-url", "jdbc:postgresql://localhost:15441/anubis",
        )
        assertEquals(ExitCode.OK, flagged.code, flagged.err)
        assertEquals(listOf("http://localhost:18081" to Path.of("/keys/flag.key")), toadieAsked)
        assertEquals(listOf(StoreUrl.parse("jdbc:postgresql://localhost:15441/anubis")), factoryCalls)
    }

    @Test
    fun `a wrong environment is exit 3 naming the variable, and --help and --version work under it`() {
        val broken = Environment.production(mapOf(Places.TOADIE_URL to "http://secret.example.com", Places.STORE_URL to "nope"))
        val result = anubis("run", "--due", env = broken)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("anubis: invalid configuration: invalid ANUBIS_TOADIE_URL; invalid ANUBIS_STORE_URL\n", result.err)
        assertEquals(ExitCode.OK, anubis("--version", env = broken).code)
        assertEquals(ExitCode.OK, anubis("run", "--help", env = broken).code)
        // A flag overrides a place, not the check of the environment: every set ANUBIS_* variable is validated as soon as the run
        // reads any place (the catalog reads the token file's), so the flags of the two wrong ones do not hide them.
        val flagged = anubis(
            "run", "--due", "--toadie-url", "http://localhost:18081", "--store-url", "jdbc:postgresql://localhost:15441/anubis",
            "--no-store", env = broken,
        )
        assertEquals(ExitCode.ERROR, flagged.code, flagged.err)
        assertEquals("anubis: invalid configuration: invalid ANUBIS_TOADIE_URL; invalid ANUBIS_STORE_URL\n", flagged.err)
    }

    @Test
    fun `ANUBIS_WORKSPACE reaches the production workspace's root`() {
        val workspace = Environment.production(mapOf(Places.WORKSPACE to "${tmp.resolve("ws")}")).workspace()
        assertEquals(tmp.resolve("ws"), (workspace as GitWorkspace).root)
        assertEquals(Environment.DEFAULT_WORKSPACE, (Environment.production(emptyMap()).workspace() as GitWorkspace).root)
    }

    @Test
    fun `a store that cannot be read makes the ratchets UNMEASURED, says so once, and is left alone`() {
        val why = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not read the baselines: connection refused"
        val stub = stub(read = why)
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("anubis: store: $why\nanubis: toadie: 1 result(s) stored\n", result.err)
        assertTrue(result.out.contains("UNMEASURED  name-length.chars ratchet  (no baseline: $why)\n"), result.out)
        assertEquals(emptyList(), stub.kept)
        assertEquals(listOf("store.baselines", "toadie.report"), events)

        // --repo has the same trouble, and the exit code is the store's even when nothing else is wrong.
        val local = anubis("run", "--repo", abc, "--pack", "ratchet.v1")
        assertEquals(ExitCode.ERROR, local.code)
        assertEquals("anubis: store: $why\n", local.err)
    }

    @Test
    fun `--due --no-store judges its ratchets UNMEASURED and keeps nothing`() {
        val stub = stub()
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due", "--no-store")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("anubis: toadie: 1 result(s) stored\n", result.err)
        assertTrue(result.out.contains("(no baseline: the store is off (--no-store))"), result.out)
        assertEquals(emptyList(), stub.kept)
        assertEquals(emptyList(), factoryCalls)
    }

    @Test
    fun `--repo reads baselines but never keeps, and a plan without a ratchet never reads`() {
        val stub = stub(accepted = mapOf(key(abc) to 3.0))
        val result = anubis("run", "--repo", abc, "--pack", "ratchet.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("", result.err)
        assertTrue(result.out.contains("value 3, baseline 3, margin 0"), result.out)
        assertEquals(1, stub.reads.size)
        assertEquals(emptyList(), stub.kept)

        val plain = anubis("run", "--repo", abc, "--pack", "names.v1")
        assertEquals(ExitCode.OK, plain.code, plain.err)
        assertEquals(1, stub.reads.size)
        assertEquals(1, factoryCalls.size)
    }

    @Test
    fun `--repo --no-store holds its ratchets silently`() {
        val result = anubis("run", "--repo", abc, "--pack", "ratchet.v1", "--no-store")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("", result.err)
        assertTrue(result.out.contains("value 3, no baseline yet"), result.out)
    }

    @Test
    fun `a due run without a ratchet only keeps, and one with nothing due opens the store only to record its attempt`() {
        val stub = stub()
        toadie = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val kept = anubis("run", "--due", "--pack", "names.v1")
        assertEquals(ExitCode.OK, kept.code, kept.err)
        assertEquals(emptyList(), stub.reads)
        assertEquals(1, stub.kept.size)

        factoryCalls.clear()
        toadie = StubToadie(events)
        val nothing = anubis("run", "--due")
        assertEquals(ExitCode.OK, nothing.code, nothing.err)
        assertEquals("anubis: toadie: nothing is due for names.v1, ratchet.v1\n", nothing.err)
        assertEquals(listOf(StoreUrl.DEFAULT), factoryCalls)
        assertEquals(1, stub.kept.size)
        assertEquals(listOf(null, "nothing due"), stub.attempts.map { it.note })
    }

    @Test
    fun `the store's URL comes from the flag, a store URL that is not this machine's is a usage error, and there is no password flag`() {
        stub()
        anubis("run", "--repo", abc, "--pack", "ratchet.v1", "--store-url", "jdbc:postgresql://localhost:15441/anubis")
        assertEquals(listOf(StoreUrl.parse("jdbc:postgresql://localhost:15441/anubis")), factoryCalls)
        val password = anubis("run", "--repo", abc, "--pack", "ratchet.v1", "--store-password-file", "/keys/store.password")
        assertEquals(ExitCode.USAGE, password.code)
        assertTrue(password.err.contains("--store-password-file"), password.err)
        listOf(
            "jdbc:postgresql://db.example.com:5441/anubis",
            "jdbc:postgresql://anubis:secret@localhost:5441/anubis",
            "jdbc:postgresql://localhost:5441/anubis?ssl=true",
            "postgres://localhost:5441/anubis",
        ).forEach { url ->
            val result = anubis("run", "--repo", abc, "--pack", "ratchet.v1", "--store-url", url)
            assertEquals(ExitCode.USAGE, result.code, url)
            assertEquals("", result.out, url)
            val refusal = "Error: invalid value for --store-url: the store URL must be jdbc:postgresql://localhost:PORT/DATABASE"
            assertTrue(result.err.contains(refusal), "$url: ${result.err}")
            assertTrue(!result.err.contains("secret"), result.err)
        }
        assertEquals(1, factoryCalls.size)
    }

    @Test
    fun `try never opens the store`() {
        val result = anubis("try", "name-length", "--repo", abc)
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(emptyList(), factoryCalls)
    }

    @Test
    fun `the production environment builds the store lazily with the built-in password`() {
        // Built, not connected: nothing listens on the port, and nothing may be asked of it here.
        assertTrue(Environment.production(emptyMap()).stacks.store(StoreUrl.DEFAULT) is PostgresStore)
    }
}
