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
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.store.PostgresStore
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.ReportUrl
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.workspace.Workspace
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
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
    }

    private var toadie = StubToadie(events)

    /** What the store factory answers: a store, null (no password file), or a refusal of the password file. */
    private var store: Store? = null
    private var passwordRefusal: String? = null
    private val factoryCalls = mutableListOf<Pair<StoreUrl, Path>>()

    /** The report URL files a run asked about; only one under [tmp] is really read, never the user's own. */
    private val reportUrlAsked = mutableListOf<Path>()

    private val environment = Environment(
        catalog = Catalog(
            listOf(pack("names.v1", Bound.AtMost(5.0)), pack("ratchet.v1", Bound.Ratchet)),
            listOf(NameLength()),
        ),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-07T18:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("store-run") },
        stacks = Stacks(
            toadie = { _, _ -> toadie },
            store = { url, file ->
                factoryCalls += url to file
                passwordRefusal?.let { throw IllegalArgumentException(it) }
                store
            },
            reportUrl = { file ->
                reportUrlAsked.add(file)
                if (file.startsWith(tmp)) ReportUrl.read(file) else null
            },
        ),
        workspace = { Workspace { error("no workspace in these tests") } },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, environment)
        return Result(code, out.toString(), err.toString())
    }

    private fun key(repo: String, pack: String = "ratchet.v1") = BaselineKey(RepoRef.of(repo).address, PackId(pack), measurement)

    private fun item(rule: String, id: Long, repository: String) =
        DueItem(rule, DueEntity(id, "service", repository.substringAfterLast('/'), repository), "UNKNOWN")

    private val abc = "https://github.com/liveweird/abc"
    private val toadieRepo = "https://github.com/liveweird/toadie"
    private val defaultPasswordFile = Environment.DEFAULT_STORE_PASSWORD_FILE
    private val noFile = "anubis: store: nothing is kept: there is no password file at $defaultPasswordFile (scripts/store.sh up)\n"

    private fun targets(vararg urls: String): String = tmp.resolve("targets.yaml").also {
        it.writeText("repos:\n" + urls.joinToString("") { url -> "  - { url: $url }\n" })
    }.toString()

    private fun stub(
        accepted: Map<BaselineKey, Double> = emptyMap(),
        read: String? = null,
        keep: String? = null,
        previous: Map<Pair<String, PackId>, Int> = emptyMap(),
    ) = StubStore(events, accepted, read, keep, previous).also { store = it }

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
        assertEquals(listOf(Environment.DEFAULT_STORE_PASSWORD_FILE), factoryCalls.map { it.second })
        assertEquals(listOf(StoreUrl.DEFAULT), factoryCalls.map { it.first })
    }

    @Test
    fun `a ratchet that breaks its baseline fails the sweep, and the run is kept all the same`() {
        val stub = stub(accepted = mapOf(key(abc) to 2.0))
        val result = anubis("run", "--all", "--targets", targets(abc, "https://github.com/liveweird/xy"))
        assertEquals(ExitCode.FAIL, result.code, result.err)
        assertTrue(result.out.contains("BREAKS      name-length.chars ratchet  value 3, baseline 2, margin -1\n"), result.out)
        assertEquals(1, stub.kept.size)
    }

    @Test
    fun `a sweep without a store password file holds its ratchets and says nothing is kept`() {
        val result = anubis("run", "--all", "--targets", targets(abc, "https://github.com/liveweird/xy"))
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(sweepNote + noFile, result.err)
        assertTrue(result.out.contains("HOLDS       name-length.chars ratchet  value 3, no baseline yet\n"), result.out)
        assertEquals(1, factoryCalls.size)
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
        assertEquals("anubis: store: 2 result(s) kept, 1 baseline(s) set or advanced\nanubis: toadie: 2 result(s) stored\n", result.err)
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

    private fun reportUrlFile(content: String): String = tmp.resolve("report.url").also { it.writeText(content) }.toString()

    private fun dueNames() = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 21, abc), item("ADR-2", 21, abc))))

    private val keptNote = "anubis: store: 2 result(s) kept, 1 baseline(s) set or advanced\n"
    private val oneKeptNote = "anubis: store: 1 result(s) kept, 1 baseline(s) set or advanced\n"

    @Test
    fun `--due with a report URL file and a kept run sends each row's link, built from the run's id`() {
        stub()
        toadie = StubToadie(
            events,
            mapOf("names.v1" to listOf(item("ADR-1", 21, abc)), "ratchet.v1" to listOf(item("ADR-2", 21, abc))),
        )
        val file = reportUrlFile("https://anubis.localhost:8091/\n")
        val result = anubis("run", "--due", "--pack", "names.v1", "--pack", "ratchet.v1", "--report-url-file", file)
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("${keptNote}anubis: toadie: 2 result(s) stored\n", result.err)
        assertEquals(
            listOf(
                "https://anubis.localhost:8091/runs/store-run#abc/names.v1",
                "https://anubis.localhost:8091/runs/store-run#abc/ratchet.v1",
            ),
            links(),
        )
        assertEquals(listOf(Path.of(file)), reportUrlAsked)
    }

    @Test
    fun `without a kept run there are no links, whether the store failed or there is none, and no note about links`() {
        val file = reportUrlFile("https://anubis.localhost:8091")
        stub(keep = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not keep the run: connection refused")
        toadie = dueNames()
        val failed = anubis("run", "--due", "--pack", "names.v1", "--report-url-file", file)
        assertEquals(ExitCode.ERROR, failed.code, failed.err)
        assertTrue("report:" !in failed.err, failed.err)
        assertEquals(listOf(null, null), links())

        store = null
        toadie = dueNames()
        val none = anubis("run", "--due", "--pack", "names.v1", "--report-url-file", file)
        assertEquals(ExitCode.OK, none.code, none.err)
        assertEquals("${noFile}anubis: toadie: 2 result(s) stored\n", none.err)
        assertEquals(listOf(null, null), links())

        toadie = dueNames()
        val off = anubis("run", "--due", "--pack", "names.v1", "--no-store", "--report-url-file", file)
        assertEquals(ExitCode.OK, off.code, off.err)
        assertEquals(listOf(null, null), links())
    }

    @Test
    fun `without a report URL file links are off and silent, and the default file is the one under the user's config`() {
        stub()
        toadie = dueNames()
        val result = anubis("run", "--due", "--pack", "names.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("${oneKeptNote}anubis: toadie: 2 result(s) stored\n", result.err)
        assertEquals(listOf(null, null), links())
        assertEquals(listOf(Environment.DEFAULT_REPORT_URL_FILE), reportUrlAsked)
        assertEquals(Path.of(System.getProperty("user.home"), ".config", "anubis", "report.url"), Environment.DEFAULT_REPORT_URL_FILE)

        // A file named but absent is the same.
        toadie = dueNames()
        val absent = anubis("run", "--due", "--pack", "names.v1", "--report-url-file", "${tmp.resolve("absent.url")}")
        assertEquals(ExitCode.OK, absent.code, absent.err)
        assertTrue("report:" !in absent.err, absent.err)
        assertEquals(listOf(null, null), links())
    }

    @Test
    fun `a report URL file that is wrong is one report note and an ERROR, and the rows go without links`() {
        stub()
        toadie = dueNames()
        val file = reportUrlFile("http://user:hunter2@anubis.localhost:8091\n")
        val result = anubis("run", "--due", "--pack", "names.v1", "--report-url-file", file)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        val why = "the report URL must be https://host.name[:port], a DNS name with a dot, without credentials, path, query or fragment"
        assertEquals("${oneKeptNote}anubis: report: the report URL file $file: $why\nanubis: toadie: 2 result(s) stored\n", result.err)
        assertTrue("hunter2" !in result.err, result.err)
        assertEquals(listOf(null, null), links())

        // A FAIL outranks it, as everywhere.
        toadie = StubToadie(events, mapOf("names.v1" to listOf(item("ADR-1", 22, toadieRepo))))
        assertEquals(ExitCode.FAIL, anubis("run", "--due", "--pack", "names.v1", "--report-url-file", file).code)
    }

    @Test
    fun `a report URL file that is wrong is a note and an ERROR even when the run was not kept, so a mistyped URL is found at once`() {
        stub()
        val file = reportUrlFile("https://anubis.8091\n")
        val why = "the report URL must be https://host.name[:port], a DNS name with a dot, without credentials, path, query or fragment"

        toadie = dueNames()
        val unkept = anubis("run", "--due", "--pack", "names.v1", "--no-store", "--report-url-file", file)

        assertEquals(ExitCode.ERROR, unkept.code, unkept.err)
        assertTrue("anubis: report: the report URL file $file: $why\n" in unkept.err, unkept.err)
        assertEquals(listOf(null, null), links())
    }

    @Test
    fun `only a reporting --due run reads the report URL file`() {
        stub()
        val file = reportUrlFile("not a url")
        toadie = dueNames()
        assertEquals(ExitCode.OK, anubis("run", "--due", "--pack", "names.v1", "--no-report-to-toadie", "--report-url-file", file).code)
        toadie = StubToadie(events)
        assertEquals(ExitCode.OK, anubis("run", "--due", "--report-url-file", file).code)
        assertEquals(ExitCode.OK, anubis("run", "--all", "--targets", targets(abc), "--report-url-file", file).code)
        assertEquals(ExitCode.OK, anubis("run", "--repo", abc, "--pack", "names.v1", "--report-url-file", file).code)
        assertEquals(emptyList(), reportUrlAsked)
    }

    @Test
    fun `the production environment reads the report URL file into links, or none when there is no file`() {
        val reader = Environment.production().stacks.reportUrl
        assertEquals(null, reader(tmp.resolve("absent.url")))
        val file = tmp.resolve("report.url").also { it.writeText("https://anubis.localhost:8091\n") }
        assertTrue(reader(file) != null)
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
    fun `a password file that cannot be used is a note, UNMEASURED ratchets, and an ERROR, whatever the mode`() {
        val why = "the store password file $defaultPasswordFile may be read by others: chmod 600 it"
        passwordRefusal = why
        val repo = anubis("run", "--repo", abc, "--pack", "ratchet.v1")
        assertEquals(ExitCode.ERROR, repo.code)
        assertEquals("anubis: store: $why\n", repo.err)
        assertTrue(repo.out.contains("(no baseline: $why)"), repo.out)

        // No ratchet to read, so the trouble shows only when the run is to be kept: still once, still an ERROR.
        val sweep = anubis("run", "--all", "--pack", "names.v1", "--targets", targets(abc))
        assertEquals(ExitCode.ERROR, sweep.code, sweep.err)
        assertEquals("anubis: sweeping 1 repo(s) with names.v1; nothing goes to Toadie\nanubis: store: $why\n", sweep.err)
    }

    @Test
    fun `--due without a store password file judges its ratchets UNMEASURED and says nothing is kept`() {
        toadie = StubToadie(events, mapOf("ratchet.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("${noFile}anubis: toadie: 1 result(s) stored\n", result.err)
        assertTrue(result.out.contains("(no baseline: there is no password file at $defaultPasswordFile)"), result.out)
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
    fun `--repo without a store holds its ratchets silently`() {
        val result = anubis("run", "--repo", abc, "--pack", "ratchet.v1")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("", result.err)
        assertTrue(result.out.contains("value 3, no baseline yet"), result.out)
    }

    @Test
    fun `a due run without a ratchet only keeps, and one with nothing due never builds the store`() {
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
        assertEquals(emptyList(), factoryCalls)
        assertEquals(1, stub.kept.size)
    }

    @Test
    fun `the store's URL and password file come from the flags, and a store URL that is not this machine's is a usage error`() {
        stub()
        anubis(
            "run", "--repo", abc, "--pack", "ratchet.v1",
            "--store-url", "jdbc:postgresql://localhost:15441/anubis", "--store-password-file", "/keys/store.password",
        )
        assertEquals(
            listOf(StoreUrl.parse("jdbc:postgresql://localhost:15441/anubis") to Path.of("/keys/store.password")),
            factoryCalls,
        )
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
    fun `the production environment has no store without a password file, and a lazy one with it`() {
        val none = Environment.production().stacks.store(StoreUrl.DEFAULT, tmp.resolve("absent.password"))
        assertEquals(null, none)

        val file = tmp.resolve("store.password").also {
            it.writeText("not-a-real-password\n")
            Files.setPosixFilePermissions(it, PosixFilePermissions.fromString("rw-------"))
        }
        // Built, not connected: nothing listens on the port, and nothing may be asked of it here.
        assertTrue(Environment.production().stacks.store(StoreUrl.DEFAULT, file) is PostgresStore)
    }
}
