package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.PairKey
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.toadie.DueItem
import ch.nokillswit.anubis.toadie.ResultRow
import ch.nokillswit.anubis.toadie.RowOutcome
import ch.nokillswit.anubis.toadie.RowStatus
import ch.nokillswit.anubis.toadie.Target
import ch.nokillswit.anubis.toadie.Toadie
import ch.nokillswit.anubis.toadie.ToadieException
import ch.nokillswit.anubis.toadie.ToadieReport
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What a 6.9 report tells of the known pairs (M2-8, DESIGN.md §7.2): the pairs Toadie accepted, and the ones it says are gone. */
class ToadiePairsTest {
    private val shared = FakeToadie.Entity(23, "service", "hammurabi", "https://github.com/liveweird/hammurabi")
    private val pack = pack("buildtime.v0", atMost("ci-durations", "jobs_over_alarm", 0.0))

    /** A run of one passing result of `buildtime.v0` for the repo. */
    private fun runOf(): Run {
        val repo = RepoRef.of("https://github.com/liveweird/hammurabi")
        val at = Instant.ofEpochMilli(1_795_900_000_000L)
        val check = CheckResult(CheckId("ci-durations"), CheckOutcome(listOf(measurement("jobs_over_alarm", 0.0))), 1)
        return Run(RunId("anubis-run-1"), "0.22.0", at, at, listOf(Evaluator.evaluate(repo, pack, listOf(check))))
    }

    @Test
    fun `the pairs a summary calls tried, accepted or gone are told from the rows of every batch`() {
        val answers = listOf(RowStatus.ACCEPTED, RowStatus.NOT_IN_SCOPE, RowStatus.DUPLICATE)
        var batch = 0
        val toadie = object : Toadie {
            override fun due(checkId: PackId, limit: Int) = emptyList<DueItem>()

            override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> =
                rows.indices.map { RowOutcome(it, answers[batch], null) }.also { batch++ }
        }
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val summary = ToadieReport.report(toadie, runOf(), mapOf(key to List(450) { Target("ADR-$it", 23) }))
        val pair = { n: Int -> PairKey("ADR-$n", PackId("buildtime.v0"), 23) }
        assertEquals((0 until 200).map(pair) + (400 until 450).map(pair), summary.accepted)
        assertEquals(summary.accepted, summary.tried)
        assertEquals((200 until 400).map(pair), summary.gone)
        assertEquals(250, summary.stored)
        assertEquals(200, summary.lines.size)
        assertFalse(summary.failed)
    }

    @Test
    fun `an answer that says the pair no longer exists makes it gone, any other answer makes it tried`() {
        val toadie = FakeToadie(
            // Unbound: only such a key is told UNKNOWN_RULE (T-CR-13).
            boundCheckIds = null,
            entities = listOf(shared, FakeToadie.Entity(24, "library", "hammurabi-lib", "https://github.com/liveweird/hammurabi")),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("buildtime.v0", scope = setOf(23), active = false),
                "ADR-3" to FakeToadie.Rule("buildtime.v0", scope = setOf(23, 24), manual = setOf(24)),
            ),
        )
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val targets = mapOf(
            key to listOf(
                Target("ADR-1", 23), Target("ADR-1", 24), Target("ADR-2", 23), Target("ADR-3", 24), Target("ADR-9", 23),
                Target("ADR-1", 99),
            ),
        )
        val summary = ToadieReport.report(toadie.client(), runOf(), targets)
        val pair = { rule: String, entity: Long -> PairKey(rule, PackId("buildtime.v0"), entity) }
        assertEquals(listOf(pair("ADR-1", 23)), summary.accepted)
        // The pair that does not exist any more: out of scope, its rule not active, its rule gone, its entity gone.
        assertEquals(listOf(pair("ADR-1", 24), pair("ADR-2", 23), pair("ADR-9", 23), pair("ADR-1", 99)), summary.gone)
        // The one answered about the row, not the pair (a mode mismatch) is tried, and so is the accepted one.
        assertEquals(listOf(pair("ADR-1", 23), pair("ADR-3", 24)), summary.tried)
        assertTrue(summary.failed, "an unknown rule is a refusal")
        // The failure is the line of the refusal, not of a skipped row that came before it.
        assertEquals(summary.lines.first { ": refused, " in it }, summary.failure)
        assertTrue(summary.lines.indexOf(summary.failure) >= 0)
    }

    @Test
    fun `a rule outside a bound key's reach is one mode mismatch, a line and a try, whether or not the rule or the entity exists`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(shared),
            rules = mapOf(
                // Moved to another check and withdrawn: out of reach with no record of the old check left, within reach with one.
                "ADR-1" to FakeToadie.Rule("buildtime.v1", scope = setOf(23), active = false),
                "ADR-2" to FakeToadie.Rule("buildtime.v1", scope = setOf(23), active = false, otherCheckIds = setOf("buildtime.v0")),
            ),
        )
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val targets = mapOf(key to listOf(Target("ADR-1", 23), Target("ADR-1", 99), Target("ADR-9", 23), Target("ADR-2", 23)))
        val summary = ToadieReport.report(toadie.client(), runOf(), targets)
        val outOfReach = "skipped, MODE_MISMATCH (No rule with that key uses this check id.)"
        assertEquals(
            listOf(
                "ADR-1 buildtime.v0 entity 23: $outOfReach",
                "ADR-1 buildtime.v0 entity 99: $outOfReach",
                "ADR-9 buildtime.v0 entity 23: $outOfReach",
                "ADR-2 buildtime.v0 entity 23: skipped, RULE_NOT_ACTIVE (The rule is not active.)",
            ),
            summary.lines,
        )
        // No trouble for the run. Only the pair within reach is known to be gone; the others wait their days and are tried again.
        assertFalse(summary.failed)
        assertEquals(listOf("ADR-1" to 23L, "ADR-1" to 99L, "ADR-9" to 23L), summary.tried.map { it.rule to it.entityId })
        assertEquals(listOf(PairKey("ADR-2", PackId("buildtime.v0"), 23)), summary.gone)
    }

    @Test
    fun `an invalid row and an answer this client does not know are tried, not gone`() {
        val answers = listOf(RowStatus.INVALID, RowStatus.UNRECOGNISED, RowStatus.AMBIGUOUS_ENTITY)
        val toadie = object : Toadie {
            override fun due(checkId: PackId, limit: Int) = emptyList<DueItem>()

            override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> =
                rows.indices.map { RowOutcome(it, answers[it], null) }
        }
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val summary = ToadieReport.report(toadie, runOf(), mapOf(key to List(3) { Target("ADR-$it", 23) }))
        assertEquals(3, summary.tried.size)
        assertEquals(emptyList(), summary.accepted)
        assertEquals(emptyList(), summary.gone)
        assertTrue(summary.failed)
    }

    @Test
    fun `a request that fails as a whole answers no row, so its pairs are neither tried, accepted nor gone`() {
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val pair = { n: Int -> PairKey("ADR-$n", PackId("buildtime.v0"), 23) }
        // 450 rows are three requests: the first is answered ACCEPTED, the second NOT_IN_SCOPE, and the one that fails is the first
        // request, or the third.
        listOf(0, 2).forEach { failing ->
            var call = 0
            val toadie = object : Toadie {
                override fun due(checkId: PackId, limit: Int) = emptyList<DueItem>()

                override fun report(runId: RunId, rows: List<ResultRow>): List<RowOutcome> {
                    val answer = if (call == 0) RowStatus.ACCEPTED else RowStatus.NOT_IN_SCOPE
                    if (call++ == failing) throw ToadieException("Toadie did not answer")
                    return rows.indices.map { RowOutcome(it, answer, null) }
                }
            }
            val summary = ToadieReport.report(toadie, runOf(), mapOf(key to List(450) { Target("ADR-$it", 23) }))
            val accepted = if (failing == 0) emptyList() else (0 until 200).map(pair)
            val gone = if (failing == 0) emptyList() else (200 until 400).map(pair)
            assertEquals(accepted, summary.accepted, "failing request $failing")
            assertEquals(accepted, summary.tried, "failing request $failing")
            assertEquals(gone, summary.gone, "failing request $failing")
            assertTrue(summary.failed, "failing request $failing")
            assertEquals("${if (failing == 0) 450 else 50} row(s) not reported: Toadie did not answer", summary.lines.last())
        }
    }
}
