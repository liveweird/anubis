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
    fun `the pairs a summary calls accepted or gone are told from the rows of every batch`() {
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
        assertEquals((200 until 400).map(pair), summary.gone)
        assertEquals(250, summary.stored)
        assertEquals(200, summary.lines.size)
        assertFalse(summary.failed)
    }

    @Test
    fun `an answer of out of scope or of a rule not active makes a pair gone, any other answer does not`() {
        val toadie = FakeToadie(
            boundCheckIds = setOf("buildtime.v0"),
            entities = listOf(shared, FakeToadie.Entity(24, "library", "hammurabi-lib", "https://github.com/liveweird/hammurabi")),
            rules = mapOf(
                "ADR-1" to FakeToadie.Rule("buildtime.v0", scope = setOf(23)),
                "ADR-2" to FakeToadie.Rule("buildtime.v0", scope = setOf(23), active = false),
                "ADR-3" to FakeToadie.Rule("buildtime.v0", scope = setOf(23, 24), manual = setOf(24)),
            ),
        )
        val key = "https://github.com/liveweird/hammurabi" to PackId("buildtime.v0")
        val targets = mapOf(
            key to listOf(Target("ADR-1", 23), Target("ADR-1", 24), Target("ADR-2", 23), Target("ADR-3", 24), Target("ADR-9", 23)),
        )
        val summary = ToadieReport.report(toadie.client(), runOf(), targets)
        val pair = { rule: String, entity: Long -> PairKey(rule, PackId("buildtime.v0"), entity) }
        assertEquals(listOf(pair("ADR-1", 23)), summary.accepted)
        assertEquals(listOf(pair("ADR-1", 24), pair("ADR-2", 23)), summary.gone)
        assertTrue(summary.failed, "an unknown rule is a refusal")
    }
}
