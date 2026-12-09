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
import ch.nokillswit.anubis.model.KnownPair
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.Pack
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PackStatus
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.store.AcceptanceOutcome
import ch.nokillswit.anubis.store.BaselineAcceptance
import ch.nokillswit.anubis.store.Recorded
import ch.nokillswit.anubis.store.Retention
import ch.nokillswit.anubis.store.RunAttempt
import ch.nokillswit.anubis.store.RunKind
import ch.nokillswit.anubis.store.Store
import ch.nokillswit.anubis.store.StoreException
import ch.nokillswit.anubis.store.StoreUrl
import ch.nokillswit.anubis.store.StoredBaseline
import ch.nokillswit.anubis.workspace.Workspace
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `anubis baseline list|accept` (DESIGN.md Q15): what the command asks the store, what it prints, and the exit code of each refusal.
 * The store is an in-process stub: no test opens a real one (the store's side is `BaselineAcceptanceTest`).
 */
class BaselineCommandTest {
    private class NameLength : Check {
        override val id = CheckId("name-length")
        override val kind = CheckKind.SCRIPT
        override val measures = setOf("chars")

        override fun run(context: CheckContext) = CheckOutcome(emptyList())
    }

    private val chars = MeasurementRef(CheckId("name-length"), "chars")
    private val repo = "https://github.com/acme/widgets"

    private fun pack(id: String, vararg thresholds: Threshold) =
        Pack(PackId(id), "naming", PackStatus.AVAILABLE, listOf(CheckId("name-length")), thresholds.toList())

    private class StubStore(
        var baselines: List<StoredBaseline> = emptyList(),
        var outcome: AcceptanceOutcome = AcceptanceOutcome.Accepted(3.0, 5.0, 12, "run-9"),
        var failure: String? = null,
    ) : Store {
        val listed = mutableListOf<Pair<String?, PackId?>>()
        val accepted = mutableListOf<Pair<BaselineAcceptance, Instant>>()

        private fun fail() = failure?.let { throw StoreException(it, IllegalStateException(it)) }

        override fun baselines(keys: Set<BaselineKey>): Map<BaselineKey, Double> = error("a baseline command never reads by keys")

        override fun record(run: Run, kind: RunKind): Recorded = error("a baseline command keeps no run")

        override fun newestRunStart(kind: RunKind): Instant? = error("a baseline command reads no run")

        override fun storedBaselines(repo: String?, pack: PackId?): List<StoredBaseline> {
            fail()
            listed += repo to pack
            return baselines
        }

        override fun accept(acceptance: BaselineAcceptance, at: Instant): AcceptanceOutcome {
            fail()
            accepted += acceptance to at
            return outcome
        }

        override fun rememberPairs(pairs: Collection<KnownPair>, at: Instant): Int = error("a baseline command remembers no pair")

        override fun stalePairs(cutoff: Instant): List<KnownPair> = error("a baseline command reads no pair")

        override fun markPairs(tried: Collection<PairKey>, reported: Collection<PairKey>, at: Instant): Int =
            error("a baseline command marks no pair")

        override fun recordAttempt(attempt: RunAttempt) = error("a baseline command records no attempt")

        override fun forgetPairs(keys: Collection<PairKey>): Int = error("a baseline command forgets no pair")

        override val retention: Retention get() = error("a baseline command prunes no run")
    }

    private var store = StubStore()
    private val storeAsked = mutableListOf<StoreUrl>()
    private var places: () -> Places = { Places.DEFAULT }

    private val environment = Environment(
        catalog = Catalog(
            listOf(pack("ratchet.v1", Threshold(chars, Bound.Ratchet)), pack("fixed.v1", Threshold(chars, Bound.AtMost(5.0)))),
            listOf(NameLength()),
        ),
        runtime = CheckRuntime(Duration.ofSeconds(5)),
        clock = Clock.fixed(Instant.parse("2026-12-08T12:00:00Z"), ZoneOffset.UTC),
        newRunId = { RunId("never") },
        stacks = Stacks(
            toadie = { _, _ -> error("a baseline command never talks to Toadie") },
            store = { url ->
                storeAsked += url
                store
            },
            places = { places() },
        ),
        workspace = { Workspace { error("a baseline command reads no repo") } },
    )

    private data class Result(val code: Int, val out: String, val err: String)

    private fun anubis(vararg args: String): Result {
        val out = StringBuilder()
        val err = StringBuilder()
        val code = run(args.toList(), out, err, environment)
        return Result(code, out.toString(), err.toString())
    }

    private fun baseline(value: Double, runId: String = "run-1", because: String? = null, name: String = "chars") =
        StoredBaseline(
            repo, PackId("ratchet.v1"), MeasurementRef(CheckId("name-length"), name), value,
            Instant.parse("2026-12-07T10:00:09Z"), runId, because,
        )

    private fun accept(vararg more: String, reason: String = "a justified one", value: String = "5") = anubis(
        "baseline", "accept", "--repo", repo, "--pack", "ratchet.v1", "--check", "name-length", "--measurement", "chars",
        "--value", value, "--reason", reason, *more,
    )

    private fun acceptArgs(pack: String = "ratchet.v1", check: String = "name-length", measurement: String = "chars", value: String = "5") =
        listOf(
            "baseline", "accept", "--repo", repo, "--pack", pack, "--check", check, "--measurement", measurement, "--value", value,
            "--reason", "x",
        )

    @Test
    fun `the root help lists baseline, and its own help lists both subcommands`() {
        assertTrue(Regex("""\n {2}baseline +[A-Z]""").containsMatchIn(anubis("--help").out))
        val help = anubis("baseline", "--help")
        assertEquals(ExitCode.OK, help.code)
        listOf("list", "accept").forEach { assertTrue(Regex("""\n {2}$it +[A-Z]""").containsMatchIn(help.out), help.out) }
    }

    @Test
    fun `list prints a header and a line per baseline, in columns, saying what set each`() {
        store.baselines = listOf(
            baseline(27.0),
            baseline(12.5, "run-4", because = "a new,\n  explained   suppression", name = "chars_total"),
        )
        val result = anubis("baseline", "list")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals(
            """
            REPO                             PACK        CHECK        MEASUREMENT  VALUE  SET                   BY
            https://github.com/acme/widgets  ratchet.v1  name-length  chars        27     2026-12-07T10:00:09Z  run run-1
            https://github.com/acme/widgets  ratchet.v1  name-length  chars_total  12.5   2026-12-07T10:00:09Z  acceptance: a new, explained suppression
            """.trimIndent() + "\n",
            result.out,
        )
        assertEquals("", result.err)
        assertEquals(listOf<Pair<String?, PackId?>>(null to null), store.listed)
        assertEquals(listOf(Places.DEFAULT.storeUrl), storeAsked)
    }

    @Test
    fun `list with nothing to show says so, and exits 0`() {
        val result = anubis("baseline", "list")
        assertEquals(ExitCode.OK, result.code)
        assertEquals("no baselines\n", result.out)
    }

    @Test
    fun `list narrows by repo and by pack, the repo as its canonical address`() {
        anubis("baseline", "list", "--repo", "https://github.com/acme/widgets.git", "--pack", "ratchet.v1")
        anubis("baseline", "list", "--pack", "ratchet.v1")
        anubis("baseline", "list", "--repo", repo)
        assertEquals(listOf<Pair<String?, PackId?>>(repo to PackId("ratchet.v1"), null to PackId("ratchet.v1"), repo to null), store.listed)
    }

    @Test
    fun `the store is the flag's, else the environment's, and a wrong environment or flag is refused`() {
        val flagged = anubis("baseline", "list", "--store-url", "jdbc:postgresql://localhost:25441/anubis")
        assertEquals(ExitCode.OK, flagged.code, flagged.err)
        assertEquals("jdbc:postgresql://localhost:25441/anubis", storeAsked.single().jdbc)

        storeAsked.clear()
        places = { Places.DEFAULT.copy(storeUrl = StoreUrl.onComposeNetwork("jdbc:postgresql://anubis-store:5432/anubis")) }
        anubis("baseline", "list")
        assertEquals("jdbc:postgresql://anubis-store:5432/anubis", storeAsked.single().jdbc)

        places = { throw IllegalArgumentException("invalid configuration: invalid ANUBIS_STORE_URL") }
        val wrong = anubis("baseline", "list")
        assertEquals(ExitCode.ERROR, wrong.code)
        assertTrue("anubis: invalid configuration: invalid ANUBIS_STORE_URL" in wrong.err, wrong.err)

        val usage = anubis("baseline", "list", "--store-url", "jdbc:postgresql://db.example.com:5432/anubis")
        assertEquals(ExitCode.USAGE, usage.code)
        assertTrue("the store URL must be" in usage.err, usage.err)
    }

    @Test
    fun `a store that cannot answer is an ERROR with the store's line, for list and for accept`() {
        store.failure = "the store at jdbc:postgresql://anubis-store:5432/anubis could not list the baselines: connection refused"
        val listing = anubis("baseline", "list")
        assertEquals(ExitCode.ERROR, listing.code)
        assertEquals("anubis: store: ${store.failure}\n", listing.err)
        assertEquals("", listing.out)

        val accepting = accept()
        assertEquals(ExitCode.ERROR, accepting.code)
        assertEquals("anubis: store: ${store.failure}\n", accepting.err)
    }

    @Test
    fun `accept hands the store the pair, the trimmed reason and the time, and prints what changed`() {
        val result = accept(reason = "  a new, explained suppression \n")
        assertEquals(ExitCode.OK, result.code, result.err)
        assertEquals("baseline accepted: $repo ratchet.v1 name-length.chars: 3 -> 5 (result 12, run run-9)\n", result.out)
        assertEquals("", result.err)
        val (acceptance, at) = store.accepted.single()
        assertEquals(BaselineAcceptance(repo, PackId("ratchet.v1"), chars, 5.0, "a new, explained suppression"), acceptance)
        assertEquals(Instant.parse("2026-12-08T12:00:00Z"), at)
    }

    @Test
    fun `accept says none for a pair that had no baseline, and honours the repo's canonical address and the store flag`() {
        store.outcome = AcceptanceOutcome.Accepted(null, 4.5, 7, "run-2")
        val result = anubis(
            "baseline", "accept", "--repo", "https://github.com/acme/widgets.git", "--pack", "ratchet.v1", "--check", "name-length",
            "--measurement", "chars", "--value", "4.5", "--reason", "why", "--store-url", "jdbc:postgresql://127.0.0.1:25441/anubis",
        )
        assertEquals("baseline accepted: $repo ratchet.v1 name-length.chars: none -> 4.5 (result 7, run run-2)\n", result.out)
        assertEquals(repo, store.accepted.single().first.repo)
        assertEquals(4.5, store.accepted.single().first.value)
        assertEquals("jdbc:postgresql://127.0.0.1:25441/anubis", storeAsked.single().jdbc)
    }

    @Test
    fun `accept that the store refuses is an ERROR with the reason, and nothing printed on stdout`() {
        listOf(
            "no result of ratchet.v1 for $repo has been kept",
            "nothing to accept: the baseline already holds the newest value 3",
            "nothing to accept: the newest value 2 is not worse than the baseline 3",
            "the newest kept value of name-length.chars is 7 (result 12, run run-9), not 5: review it and accept that value",
        ).forEach { why ->
            store.outcome = AcceptanceOutcome.Refused(why)
            val result = accept()
            assertEquals(ExitCode.ERROR, result.code)
            assertEquals("anubis: $why\n", result.err)
            assertEquals("", result.out)
        }
    }

    @Test
    fun `a reason that is blank or over 500 characters is a usage error, and the store is never asked`() {
        listOf("", "   ", " \n ").forEach { reason ->
            val result = accept(reason = reason)
            assertEquals(ExitCode.USAGE, result.code, reason)
            assertTrue("the reason must say why the regression is justified" in result.err, result.err)
        }
        val tooLong = accept(reason = "x".repeat(501))
        assertEquals(ExitCode.USAGE, tooLong.code)
        assertTrue("the reason must be at most 500 characters" in tooLong.err, tooLong.err)
        assertEquals(ExitCode.OK, accept(reason = "x".repeat(500)).code)
        assertEquals(1, store.accepted.size)
        assertEquals(emptyList(), storeAsked.dropLast(1))
    }

    @Test
    fun `--value is read as a number and handed to the store, and a word is a usage error`() {
        listOf("5" to 5.0, "12.5" to 12.5, "-0.25" to -0.25, "1e2" to 100.0).forEach { (raw, number) ->
            val result = accept(value = raw)
            assertEquals(ExitCode.OK, result.code, "$raw: ${result.err}")
            assertEquals(number, store.accepted.last().first.value, raw)
        }
        val notANumber = accept(value = "five")
        assertEquals(ExitCode.USAGE, notANumber.code)
        assertTrue("invalid value for --value: 'five' is not a number" in notANumber.err, notANumber.err)
        assertEquals(4, store.accepted.size)
    }

    @Test
    fun `a pack Anubis does not have, or has with no ratchet on that measurement, is a usage error naming what it has`() {
        val unknown = anubis(
            "baseline", "accept", "--repo", repo, "--pack", "nope.v1", "--check", "name-length", "--measurement", "chars",
            "--value", "5", "--reason", "why",
        )
        assertEquals(ExitCode.USAGE, unknown.code)
        assertTrue("unknown pack nope.v1; known: fixed.v1, ratchet.v1" in unknown.err, unknown.err)

        val fixed = anubis(
            "baseline", "accept", "--repo", repo, "--pack", "fixed.v1", "--check", "name-length", "--measurement", "chars",
            "--value", "5", "--reason", "why",
        )
        assertEquals(ExitCode.USAGE, fixed.code)
        assertTrue("pack fixed.v1 has no ratchet on name-length.chars; its ratchets: none" in fixed.err, fixed.err)

        val another = anubis(
            "baseline", "accept", "--repo", repo, "--pack", "ratchet.v1", "--check", "name-length", "--measurement", "words",
            "--value", "5", "--reason", "why",
        )
        assertEquals(ExitCode.USAGE, another.code)
        assertTrue("pack ratchet.v1 has no ratchet on name-length.words; its ratchets: name-length.chars" in another.err, another.err)
        assertEquals(emptyList(), store.accepted)
        assertEquals(emptyList(), storeAsked)
    }

    @Test
    fun `a missing option, or an id or a name that is none, is a usage error`() {
        listOf(
            listOf("baseline"),
            listOf("baseline", "accept"),
            listOf("baseline", "accept", "--repo", repo, "--pack", "ratchet.v1", "--check", "name-length", "--measurement", "chars"),
            // --value is required, and a number that is finite
            listOf(
                "baseline", "accept", "--repo", repo, "--pack", "ratchet.v1", "--check", "name-length", "--measurement", "chars",
                "--reason", "x",
            ),
            acceptArgs(value = "five"),
            acceptArgs(value = ""),
            acceptArgs(value = "NaN"),
            acceptArgs(value = "Infinity"),
            acceptArgs(pack = "Ratchet"),
            acceptArgs(check = "Name Length"),
            acceptArgs(measurement = "Chars!"),
            listOf("baseline", "list", "--pack", "Ratchet"),
            listOf("baseline", "list", "--repo", "https://example.com/"),
            listOf("baseline", "frobnicate"),
        ).forEach { args ->
            assertEquals(ExitCode.USAGE, anubis(*args.toTypedArray()).code, args.toString())
        }
        assertEquals(emptyList(), storeAsked)
    }
}
