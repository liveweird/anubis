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
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.toadie.DueEntity
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.EntityRef
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.toadie.ToadieException
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The known (rule, pack, entity) pairs of `anubis run --due` (M2-8, M5-2, DESIGN.md §7.2): remembered from 6.8, added with
 * `--known-older-than`, marked when Toadie accepts a row and forgotten when it says the record is out of scope. In-process Toadie and
 * an in-memory store ([KnownPairsMemory]); no test opens a real one.
 */
class KnownPairsRunTest {
    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext) =
            CheckOutcome(listOf(Measurement("chars", context.repo.name.length.toDouble(), "count", Direction.LOWER_IS_BETTER)))
    }

    private fun pack(id: String, status: PackStatus = PackStatus.AVAILABLE) = Pack(
        PackId(id), "naming", status, listOf(CheckId("name-length")),
        listOf(Threshold(MeasurementRef(CheckId("name-length"), "chars"), Bound.AtMost(9.0))),
    )

    /** Toadie as the CLI sees it: the due items per pack, a check id the key is bound to, and the status each row is answered with. */
    private class StubToadie(
        val due: Map<String, List<DueItem>> = emptyMap(),
        val bound: Set<String> = setOf("names.v1", "flaky.v1"),
        val broken: Set<String> = emptySet(),
        val failingReports: Set<Int> = emptySet(),
        val answer: (ResultRow) -> RowStatus = { RowStatus.ACCEPTED },
    ) : Toadie {
        val reports = mutableListOf<List<ResultRow>>()
        private var requests = 0

        override fun due(checkId: PackId, limit: Int): List<DueItem> {
            if (checkId.value in broken) throw ToadieException("Toadie did not answer for ${checkId.value}")
            if (checkId.value !in bound) throw ToadieException("Toadie answered 403 for the due work", status = 403)
            return due[checkId.value].orEmpty()
        }

        override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
            // A request that fails as a whole (the n-th, from 0) answers no row and is not in `reports`.
            if (requests++ in failingReports) throw ToadieException("Toadie did not answer")
            reports += rows
            return rows.mapIndexed { index, row -> RowOutcome(index, answer(row), null) }
        }
    }

    private val now = Instant.parse("2026-12-08T12:00:00Z")
    private val abc = "https://github.com/liveweird/abc"
    private val xyz = "https://github.com/liveweird/xyz"
    private val ghi = "https://github.com/liveweird/ghi"
    private val jkl = "https://github.com/liveweird/jkl"

    private var toadie = StubToadie()
    private val store = KeepingStore()
    private val pairs = store.pairs
    private val factoryCalls = mutableListOf<StoreUrl>()
    private var packs = listOf(pack("names.v1"))

    private fun environment() = Environment(
        catalog = Catalog(packs, listOf(NameLength())),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(now, ZoneOffset.UTC),
        newRunId = { RunId("pairs-run") },
        stacks = Stacks(
            toadie = { _, _ -> toadie },
            store = { url ->
                factoryCalls += url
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

    private fun item(rule: String, id: Long, repository: String) =
        DueItem(rule, DueEntity(id, "service", repository.substringAfterLast('/'), repository), "UNKNOWN")

    private fun key(rule: String, id: Long, pack: String = "names.v1") = PairKey(rule, PackId(pack), id)

    /** A known pair last tried, and reported, at [triedAt] (null: never). */
    private fun know(id: Long, repo: String, triedAt: Instant?, pack: String = "names.v1", rule: String = "ADR-1") =
        pairs.know(rule, pack, id, repo, triedAt)

    /** What was sent to Toadie, as "rule entity", in order. */
    private fun sent() = toadie.reports.flatten().map { "${it.rule} ${(it.entity as EntityRef.ById).id}" }

    private fun kept(results: Int) = "anubis: store: $results result(s) kept, 0 baseline(s) set or advanced\n"

    private fun line(remembered: Int, forgotten: Int, added: Int? = null, days: Int = 7, heldBack: Int = 0): String {
        val held = if (heldBack == 0) "" else "; $heldBack held back for the next run"
        val adding = if (added == null) "" else ", $added added (last tried over $days days ago$held)"
        return "anubis: known pairs: $remembered remembered$adding, $forgotten forgotten\n"
    }

    private fun stored(count: Int) = "anubis: toadie: $count result(s) stored\n"

    private val days7 = now.minus(Duration.ofDays(7))

    @Test
    fun `every due run remembers what 6_8 returned and marks what Toadie accepted, with or without the flag`() {
        know(21, "https://github.com/liveweird/old", Instant.parse("2026-11-20T00:00:00Z"))
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc), item("ADR-2", 21, abc), item("ADR-1", 22, xyz))))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(kept(2) + stored(3) + line(remembered = 3, forgotten = 0), result.err)
        val seen = Instant.parse("2026-11-01T00:00:00Z")
        // A pair seen before has its repository and last-seen time updated; the other two are new.
        assertEquals(
            mapOf(
                key("ADR-1", 21) to KnownPairsMemory.Row(abc, seen, now, now, now),
                key("ADR-2", 21) to KnownPairsMemory.Row(abc, now, now, now, now),
                key("ADR-1", 22) to KnownPairsMemory.Row(xyz, now, now, now, now),
            ),
            pairs.rows,
        )
    }

    @Test
    fun `a duplicate row is accepted too, and a row Toadie answered without accepting it is tried but not reported`() {
        toadie = StubToadie(
            mapOf("names.v1" to listOf(item("ADR-1", 21, abc), item("ADR-1", 22, xyz), item("ADR-1", 23, ghi), item("ADR-1", 24, jkl))),
            answer = {
                when ((it.entity as EntityRef.ById).id) {
                    21L -> RowStatus.DUPLICATE
                    22L -> RowStatus.MODE_MISMATCH
                    23L -> RowStatus.INVALID
                    else -> RowStatus.AMBIGUOUS_ENTITY
                }
            },
        )
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(now, pairs.rows.getValue(key("ADR-1", 21)).lastReportedAt)
        // Any row-level answer, a skipped or a refused row too, is a try: the pair waits, it is not re-run at every hourly run.
        listOf(21L, 22L, 23L, 24L).forEach { assertEquals(now, pairs.rows.getValue(key("ADR-1", it)).lastTriedAt, "$it") }
        listOf(22L, 23L, 24L).forEach { assertNull(pairs.rows.getValue(key("ADR-1", it)).lastReportedAt, "$it") }
        assertTrue(result.err.endsWith(line(remembered = 4, forgotten = 0)), result.err)
    }

    @Test
    fun `a pair 6_9 says no longer exists is forgotten, a mode mismatch or a refusal about the row is not`() {
        val mno = "https://github.com/liveweird/mno"
        toadie = StubToadie(
            mapOf(
                "names.v1" to listOf(
                    item("ADR-1", 21, abc), item("ADR-1", 22, xyz), item("ADR-1", 23, ghi), item("ADR-1", 24, jkl), item("ADR-1", 25, mno),
                    item("ADR-1", 26, "https://github.com/liveweird/pqr"),
                ),
            ),
            answer = {
                when ((it.entity as EntityRef.ById).id) {
                    21L -> RowStatus.NOT_IN_SCOPE
                    22L -> RowStatus.RULE_NOT_ACTIVE
                    23L -> RowStatus.MODE_MISMATCH
                    24L -> RowStatus.UNKNOWN_RULE
                    25L -> RowStatus.UNKNOWN_ENTITY
                    else -> RowStatus.INVALID
                }
            },
        )
        val result = anubis("run", "--due")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(setOf(key("ADR-1", 23), key("ADR-1", 26)), pairs.rows.keys)
        assertTrue(result.err.endsWith(line(remembered = 6, forgotten = 4)), result.err)
    }

    @Test
    fun `the flag adds the known pairs nobody tried for DAYS days, the one tried exactly DAYS days ago included`() {
        know(31, xyz, null)
        know(32, ghi, now.minus(Duration.ofDays(8)))
        know(33, jkl, days7)
        know(34, "https://github.com/liveweird/mno", days7.plusMillis(1))
        know(35, "https://github.com/liveweird/pqr", now.minus(Duration.ofDays(1)))

        // Without the flag nothing is due, so nothing runs and there is no line; the store is opened only to record the attempt.
        val idle = anubis("run", "--due")
        assertEquals("anubis: toadie: nothing is due for names.v1\n", idle.err)
        assertEquals(listOf(StoreUrl.DEFAULT), factoryCalls)
        assertEquals(emptyList(), sent())
        factoryCalls.clear()

        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(kept(3) + stored(3) + line(remembered = 0, forgotten = 0, added = 3), result.err)
        assertEquals(listOf("ADR-1 31", "ADR-1 32", "ADR-1 33"), sent().sorted())
        assertEquals(
            listOf(31L to now, 32L to now, 33L to now, 34L to days7.plusMillis(1), 35L to now.minus(Duration.ofDays(1))),
            pairs.rows.map { (key, row) -> key.entityId to row.lastReportedAt },
        )
        assertEquals(
            listOf(31L to now, 32L to now, 33L to now, 34L to days7.plusMillis(1), 35L to now.minus(Duration.ofDays(1))),
            pairs.rows.map { (key, row) -> key.entityId to row.lastTriedAt },
        )
        // Marked, not remembered: they were not seen in 6.8.
        assertEquals(Instant.parse("2026-11-01T00:00:00Z"), pairs.rows.getValue(key("ADR-1", 31)).lastSeenAt)
    }

    @Test
    fun `a pair Toadie skipped or refused has been tried, so it waits its DAYS like an accepted one`() {
        know(31, xyz, null)
        know(32, ghi, null)
        know(33, jkl, null)
        toadie = StubToadie(
            answer = {
                when ((it.entity as EntityRef.ById).id) {
                    31L -> RowStatus.MODE_MISMATCH
                    32L -> RowStatus.INVALID
                    else -> RowStatus.ACCEPTED
                }
            },
        )
        val first = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.ERROR, first.code, first.err)
        assertEquals(listOf(31L to now, 32L to now, 33L to now), pairs.rows.map { (key, row) -> key.entityId to row.lastTriedAt })
        assertEquals(listOf(null, null, now), pairs.rows.map { it.value.lastReportedAt })
        assertEquals(3, sent().size)

        // The next run, an hour on, finds nothing stale: the skipped and the refused pair are not run again.
        val before = toadie.reports.size
        val second = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, second.code, second.err)
        assertEquals("anubis: toadie: nothing is due for names.v1\n" + line(0, 0, added = 0), second.err)
        assertEquals(before, toadie.reports.size)
    }

    @Test
    fun `a repository 6_8 shows for an entity moves every known pair of the entity`() {
        val old = "https://github.com/liveweird/old"
        know(21, old, now, rule = "ADR-1")
        know(21, old, now, rule = "ADR-2")
        know(22, old, now, rule = "ADR-1")
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            listOf(abc, abc, old),
            listOf(key("ADR-1", 21), key("ADR-2", 21), key("ADR-1", 22)).map { pairs.rows.getValue(it).repo },
        )
    }

    @Test
    fun `one run adds the pairs of 16 repos at most, the longest-waiting first, and says how many it held back`() {
        val repos = (10..26).map { "https://github.com/liveweird/r$it" }
        repos.forEachIndexed { index, repo -> know(100L + index, repo, null) }
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(kept(16) + stored(16) + line(remembered = 0, forgotten = 0, added = 16, heldBack = 1), result.err)
        assertEquals((100L..115L).map { "ADR-1 $it" }, sent())
        assertNull(pairs.rows.getValue(key("ADR-1", 116)).lastTriedAt)

        // The one held back is the longest-waiting now: the next run takes it, and holds nothing back.
        val next = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, next.code, next.err)
        assertEquals(kept(1) + stored(1) + line(remembered = 0, forgotten = 0, added = 1), next.err)
        assertEquals(listOf("ADR-1 116"), sent().takeLast(1))
    }

    private fun knowMany(count: Int) {
        (1..count).forEach { know(1000L + it, abc, null, rule = "ADR-$it") }
    }

    @Test
    fun `a request to Toadie that fails marks no pair and forgets none, whether it is the first or a later one`() {
        knowMany(201)
        toadie = StubToadie(failingReports = setOf(0), answer = { RowStatus.NOT_IN_SCOPE })
        val first = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.ERROR, first.code, first.err)
        assertTrue(first.err.contains("anubis: toadie: 201 row(s) not reported: Toadie did not answer\n"), first.err)
        assertTrue(first.err.endsWith(line(remembered = 0, forgotten = 0, added = 201)), first.err)
        assertEquals(201, pairs.rows.size)
        assertEquals(setOf(null), pairs.rows.values.map { it.lastTriedAt }.toSet())
        assertEquals(setOf(null), pairs.rows.values.map { it.lastReportedAt }.toSet())

        // The second request of two fails: the 200 rows of the first were answered, and only those are marked.
        toadie = StubToadie(failingReports = setOf(1))
        val later = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.ERROR, later.code, later.err)
        assertTrue(later.err.contains("anubis: toadie: 1 row(s) not reported: Toadie did not answer\n"), later.err)
        assertEquals(201, pairs.rows.size)
        assertEquals(200, pairs.rows.values.count { it.lastTriedAt == now && it.lastReportedAt == now }, later.err)
        assertEquals(1, pairs.rows.values.count { it.lastTriedAt == null && it.lastReportedAt == null }, later.err)
    }

    @Test
    fun `a request to Toadie that fails after a batch of gone pairs forgets that batch only`() {
        knowMany(201)
        toadie = StubToadie(failingReports = setOf(1), answer = { RowStatus.UNKNOWN_ENTITY })
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertTrue(result.err.endsWith(line(remembered = 0, forgotten = 200, added = 201)), result.err)
        assertEquals(1, pairs.rows.size)
        assertNull(pairs.rows.values.single().lastTriedAt)
    }

    @Test
    fun `DAYS of 0 adds every known pair, one reported this very instant included`() {
        know(31, xyz, now)
        know(32, ghi, null)
        val result = anubis("run", "--due", "--known-older-than", "0")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(kept(2) + stored(2) + line(remembered = 0, forgotten = 0, added = 2, days = 0), result.err)
        assertEquals(listOf("ADR-1 31", "ADR-1 32"), sent().sorted())
    }

    @Test
    fun `a pair that is both due and known is assessed and reported once, and a known pair of a due repo shares its assessment`() {
        know(21, abc, null)
        know(22, abc, null)
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, result.code, result.err)
        // One repo, one assessment, two rows: the due pair 21, and the known pair 22 of the same repo.
        assertEquals(kept(1) + stored(2) + line(remembered = 1, forgotten = 0, added = 1), result.err)
        assertEquals(listOf("ADR-1 21", "ADR-1 22"), sent())
        assertEquals(1, result.out.lines().count { it.startsWith("abc ") }, result.out)
    }

    @Test
    fun `the pairs of a pack that was not polled or not answered are left alone, not assessed and not forgotten`() {
        packs = listOf(pack("names.v1"), pack("other.v1"), pack("flaky.v1"), pack("draft.v1", PackStatus.INCUBATING))
        know(31, xyz, null)
        know(41, ghi, null, pack = "other.v1")
        know(42, jkl, null, pack = "flaky.v1")
        know(43, abc, null, pack = "draft.v1")
        toadie = StubToadie(bound = setOf("names.v1", "flaky.v1"), broken = setOf("flaky.v1"))
        val result = anubis("run", "--due", "--known-older-than", "0")
        // other.v1: the key is not bound to it (skipped); flaky.v1: Toadie did not answer (a note); draft.v1: incubating, not polled.
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            "anubis: toadie: other.v1: skipped, the report key is not bound to it (bind it in Toadie to report it)\n" +
                "anubis: toadie: flaky.v1: Toadie did not answer for flaky.v1\n" + kept(1) + stored(1) +
                line(remembered = 0, forgotten = 0, added = 1, days = 0),
            result.err,
        )
        assertEquals(listOf("ADR-1 31"), sent())
        assertEquals(4, pairs.rows.size)
        listOf(41L to "other.v1", 42L to "flaky.v1", 43L to "draft.v1").forEach { (id, pack) ->
            assertNull(pairs.rows.getValue(key("ADR-1", id, pack)).lastReportedAt, pack)
        }

        // --pack narrows the polled packs, so the others' pairs are not added either.
        toadie = StubToadie(bound = setOf("names.v1", "other.v1", "flaky.v1"))
        val narrowed = anubis("run", "--due", "--pack", "other.v1", "--known-older-than", "0")
        assertEquals(ExitCode.OK, narrowed.code, narrowed.err)
        assertEquals(listOf("ADR-1 41"), sent().takeLast(1))
    }

    @Test
    fun `a known pair that Toadie says is out of scope is forgotten, whether or not the record was due`() {
        know(31, xyz, null)
        know(32, ghi, null)
        toadie = StubToadie(
            mapOf("names.v1" to listOf(item("ADR-1", 21, abc))),
            answer = { if ((it.entity as EntityRef.ById).id == 21L) RowStatus.ACCEPTED else RowStatus.RULE_NOT_ACTIVE },
        )
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertTrue(result.err.endsWith(line(remembered = 1, forgotten = 2, added = 2)), result.err)
        assertEquals(setOf(key("ADR-1", 21)), pairs.rows.keys)
    }

    @Test
    fun `a known pair whose repository cannot be assessed is a note and an ERROR, and the rest goes ahead`() {
        know(31, "http://insecure.example.com/x/abc", null)
        know(32, "https://github.com/other/abc", null)
        know(33, jkl, null)
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            "anubis: known pairs: ADR-1 names.v1 entity 31, a known pair, has the repository " +
                "'http://insecure.example.com/x/abc', which is not an https address of a repo, so it cannot be assessed\n" +
                "anubis: known pairs: ADR-1 names.v1 entity 32, a known pair, has the repository https://github.com/other/abc, " +
                "named abc like $abc, which this run assesses already, so it cannot be assessed\n" +
                kept(2) + stored(2) + line(remembered = 1, forgotten = 0, added = 1),
            result.err,
        )
        assertEquals(listOf("ADR-1 21", "ADR-1 33"), sent())
    }

    @Test
    fun `with --no-report-to-toadie the known pairs are assessed, but nothing is reported and nothing is marked`() {
        know(31, xyz, null)
        val result = anubis("run", "--due", "--known-older-than", "7", "--no-report-to-toadie")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(kept(1) + line(remembered = 0, forgotten = 0, added = 1), result.err)
        assertEquals(emptyList(), toadie.reports)
        assertNull(pairs.rows.getValue(key("ADR-1", 31)).lastReportedAt)
    }

    @Test
    fun `with the flag a run with nothing due and nothing known still says what it did`() {
        val result = anubis("run", "--due", "--known-older-than", "7")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("anubis: toadie: nothing is due for names.v1\n" + line(0, 0, added = 0), result.err)
        assertEquals(1, factoryCalls.size)
    }

    @Test
    fun `--no-store remembers nothing and says nothing about pairs`() {
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc))))
        val result = anubis("run", "--due", "--no-store")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(stored(1), result.err)
        assertEquals(emptyList(), factoryCalls)
        assertEquals(emptyMap(), pairs.rows)
    }

    private val why = "the store at jdbc:postgresql://127.0.0.1:5441/anubis could not do it: connection refused"

    private fun failing(operation: String, answer: RowStatus = RowStatus.ACCEPTED): Result {
        pairs.failures[operation] = why
        toadie = StubToadie(mapOf("names.v1" to listOf(item("ADR-1", 21, abc))), answer = { answer })
        return anubis("run", "--due", "--known-older-than", "7")
    }

    @Test
    fun `a store that cannot remember is one note and an ERROR, and the due work still goes to Toadie`() {
        val result = failing("remember")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        // A store that gave up has no counts to give: the line would read as fact.
        assertEquals("anubis: store: $why\n" + stored(1), result.err)
        assertEquals(listOf("ADR-1 21"), sent())
    }

    @Test
    fun `a store that cannot be read for the known pairs is one note and an ERROR, and the due work still goes to Toadie`() {
        val result = failing("stale")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals("anubis: store: $why\n" + stored(1), result.err)
        assertEquals(listOf("ADR-1 21"), sent())
    }

    @Test
    fun `a store that cannot mark the pairs answered is one note and an ERROR`() {
        val result = failing("mark")
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(kept(1) + stored(1) + "anubis: store: $why\n", result.err)
    }

    @Test
    fun `a store that cannot forget a pair is one note and an ERROR`() {
        val result = failing("forget", answer = RowStatus.NOT_IN_SCOPE)
        assertEquals(ExitCode.ERROR, result.code, result.err)
        assertEquals(
            kept(1) + stored(0) + "anubis: toadie: ADR-1 names.v1 entity 21: skipped, NOT_IN_SCOPE\n" + "anubis: store: $why\n",
            result.err,
        )
        assertEquals(setOf(key("ADR-1", 21)), pairs.rows.keys)
    }

    @Test
    fun `--known-older-than is for a --due run that uses the store, and a number of days from 0`() {
        val usage = mapOf(
            listOf("--repo", abc, "--pack", "names.v1", "--known-older-than", "7") to
                "--known-older-than goes with --due: it names the known pairs a due run adds",
            listOf("--all", "--known-older-than", "7") to "--known-older-than goes with --due",
            listOf("--due", "--no-store", "--known-older-than", "7") to
                "--known-older-than reads the known pairs from the history store: name no --no-store",
            listOf("--due", "--known-older-than", "-1") to "invalid value for --known-older-than",
            listOf("--due", "--known-older-than", "week") to "invalid value for --known-older-than",
        )
        usage.forEach { (args, message) ->
            val result = anubis("run", *args.toTypedArray())
            assertEquals(ExitCode.USAGE, result.code, "$args: ${result.err}")
            assertEquals("", result.out, "$args")
            assertTrue(message in result.err, "$args: ${result.err}")
        }
        assertEquals(emptyList(), factoryCalls)
        assertEquals(emptyList(), toadie.reports)
    }
}
