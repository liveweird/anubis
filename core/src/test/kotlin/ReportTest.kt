package ch.nokillswit.anubis

import ch.nokillswit.anubis.engine.Evaluator
import ch.nokillswit.anubis.model.BaselineKey
import ch.nokillswit.anubis.model.Baselines
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.CheckResult
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.MeasurementRef
import ch.nokillswit.anubis.model.PackId
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Run
import ch.nokillswit.anubis.model.RunId
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.Threshold
import ch.nokillswit.anubis.model.Trait
import ch.nokillswit.anubis.model.display
import ch.nokillswit.anubis.report.JsonReport
import ch.nokillswit.anubis.report.TextReport
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReportTest {
    private val repo = RepoRef.of("https://github.com/liveweird/hammurabi")
    private val buildtime =
        pack("buildtime.v0", atMost("ci-durations", "server_median_s", 540.0), atMost("ci-durations", "web_median_s", 120.0))
    private val coverage = pack("tests.v1", atLeast("coverage", "line_pct", 90.0))
    private val findings = (1..7).map { Finding("server/build.gradle.kts", it, Severity.MEDIUM, "slow test class $it") }
    private val durations = CheckResult(
        CheckId("ci-durations"),
        CheckOutcome(
            listOf(
                Measurement("server_median_s", 600.0, "s", Direction.LOWER_IS_BETTER),
                Measurement("web_median_s", 95.5, "s", Direction.LOWER_IS_BETTER),
            ),
            findings,
            Provenance("github-api", "2022-11-28"),
        ),
        1234,
    )
    private val noCoverage = CheckResult(CheckId("coverage"), CheckOutcome.failed("no Kover report in the last CI run"), 5)
    private val run = Run(
        RunId("anubis-20261206T180000Z-abc123"),
        "0.2.0",
        Instant.parse("2026-12-06T18:00:00Z"),
        Instant.parse("2026-12-06T18:00:02.5Z"),
        listOf(Evaluator.evaluate(repo, buildtime, listOf(durations)), Evaluator.evaluate(repo, coverage, listOf(noCoverage))),
    )

    @Test
    fun `the text report shows each verdict, every threshold with its margin, check errors and the first findings`() {
        val expected = """
            anubis 0.2.0 · run anubis-20261206T180000Z-abc123 · 2026-12-06T18:00:00Z · 2500 ms

            hammurabi  buildtime.v0  FAIL  score 50
              BREAKS      ci-durations.server_median_s <= 540  value 600, margin -60
              HOLDS       ci-durations.web_median_s <= 120  value 95.5, margin 24.5
              ci-durations: server/build.gradle.kts:1: slow test class 1
              ci-durations: server/build.gradle.kts:2: slow test class 2
              ci-durations: server/build.gradle.kts:3: slow test class 3
              ci-durations: server/build.gradle.kts:4: slow test class 4
              ci-durations: server/build.gradle.kts:5: slow test class 5
              ci-durations: … 2 more finding(s)

            hammurabi  tests.v1  ERROR  score 0
              UNMEASURED  coverage.line_pct >= 90  (no value)
              check coverage could not measure: no Kover report in the last CI run

            2 result(s): 0 PASS · 1 FAIL · 1 ERROR

        """.trimIndent()
        assertEquals(expected, TextReport.render(run))
    }

    @Test
    fun `the json report carries everything, every finding included`() {
        val json = Json.parseToJsonElement(JsonReport.render(run)).jsonObject
        assertEquals("anubis.run.v3", json.str("format"))
        assertEquals("anubis-20261206T180000Z-abc123", json.str("runId"))
        assertEquals("0.2.0", json.str("anubisVersion"))
        assertEquals("2026-12-06T18:00:00Z", json.str("startedAt"))
        assertEquals("2026-12-06T18:00:02.500Z", json.str("finishedAt"))
        val (first, second) = json.getValue("results").jsonArray.map { it.jsonObject }
        assertEquals("""{"name":"hammurabi","address":"https://github.com/liveweird/hammurabi"}""", first.getValue("repo").toString())
        assertEquals("FAIL", first.str("verdict"))
        assertEquals(
            """{"measurement":"ci-durations.server_median_s","bound":{"kind":"AT_MOST","value":540.0},""" +
                """"value":600.0,"margin":-60.0,"outcome":"BREAKS"}""",
            first.getValue("thresholds").jsonArray[0].toString(),
        )
        val check = first.getValue("checks").jsonArray.single().jsonObject
        assertEquals(7, check.getValue("findings").jsonArray.size)
        assertEquals("""{"source":"github-api","version":"2022-11-28"}""", check.getValue("provenance").toString())
        assertEquals(
            """{"name":"web_median_s","value":95.5,"unit":"s","direction":"LOWER_IS_BETTER"}""",
            check.getValue("measurements").jsonArray[1].toString(),
        )
        assertEquals(
            """{"measurement":"coverage.line_pct","bound":{"kind":"AT_LEAST","value":90.0},""" +
                """"value":null,"margin":null,"outcome":"UNMEASURED"}""",
            second.getValue("thresholds").jsonArray.single().toString(),
        )
        val failed = second.getValue("checks").jsonArray.single().jsonObject
        assertEquals("no Kover report in the last CI run", failed.str("error"))
        assertEquals("null", failed.getValue("provenance").toString())
    }

    private val partial = pack(
        "partial.v1",
        atLeast("a", "n", 1.0),
        atLeast("b", "n", 1.0),
        appliesTo = mapOf("b" to setOf(Trait.REACT)),
    )
    private val none = pack("none.v1", atLeast("b", "n", 1.0), appliesTo = mapOf("b" to setOf(Trait.REACT)))
    private val skipped = mapOf(CheckId("b") to "needs react")
    private val applicability = Run(
        RunId("anubis-20261206T180000Z-abc123"),
        "0.7.0",
        Instant.parse("2026-12-06T18:00:00Z"),
        Instant.parse("2026-12-06T18:00:01Z"),
        listOf(
            Evaluator.evaluate(repo, partial, listOf(CheckResult(CheckId("a"), CheckOutcome(listOf(measurement("n", 5.0))), 1)), skipped),
            Evaluator.evaluate(repo, none, emptyList(), skipped),
        ),
    )

    @Test
    fun `the text report gives a threshold that does not apply its reason, and a pack that does not apply no score`() {
        val expected = """
            anubis 0.7.0 · run anubis-20261206T180000Z-abc123 · 2026-12-06T18:00:00Z · 1000 ms

            hammurabi  partial.v1  PASS  score 100
              HOLDS       a.n >= 1  value 5, margin 4
              NOT_APPLICABLE  b.n >= 1  (needs react)

            hammurabi  none.v1  NOT_APPLICABLE
              NOT_APPLICABLE  b.n >= 1  (needs react)

            2 result(s): 1 PASS · 0 FAIL · 0 ERROR · 1 NOT_APPLICABLE

        """.trimIndent()
        assertEquals(expected, TextReport.render(applicability))
    }

    @Test
    fun `the json report has a null score and the reasons for a pack that does not apply`() {
        val (first, second) = Json.parseToJsonElement(JsonReport.render(applicability)).jsonObject.getValue("results").jsonArray
            .map { it.jsonObject }
        assertEquals("""{"b":"needs react"}""", first.getValue("notApplicable").toString())
        assertEquals("100", first.getValue("score").toString())
        assertEquals("NOT_APPLICABLE", second.str("verdict"))
        assertEquals("null", second.getValue("score").toString())
        assertEquals("[]", second.getValue("checks").toString())
        assertEquals("NOT_APPLICABLE", second.getValue("thresholds").jsonArray.single().jsonObject.str("outcome"))
        assertEquals("{}", Json.parseToJsonElement(JsonReport.render(run)).jsonObject.getValue("results").jsonArray[0].jsonObject
            .getValue("notApplicable").toString())
    }

    private val fractional = Run(
        RunId("anubis-20261206T180000Z-abc123"),
        "0.12.0",
        Instant.parse("2026-12-06T18:00:00Z"),
        Instant.parse("2026-12-06T18:00:01Z"),
        listOf(
            Evaluator.evaluate(
                repo,
                pack(
                    "rounding.v1",
                    atMost("a", "m", 6.0), atLeast("a", "use_pct", 50.0), atMost("a", "tiny", 1.0), atMost("a", "big", 1e10),
                ),
                listOf(
                    CheckResult(
                        CheckId("a"),
                        CheckOutcome(
                            listOf(
                                Measurement("m", 10.17320987654321, "s", Direction.LOWER_IS_BETTER),
                                Measurement("use_pct", 59.599999999999994, "pct", Direction.HIGHER_IS_BETTER),
                                Measurement("tiny", 0.004, "s", Direction.LOWER_IS_BETTER),
                                Measurement("big", 12345678901.5, "s", Direction.LOWER_IS_BETTER),
                            ),
                        ),
                        1,
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `the text report rounds a fractional value and margin to two decimals, trims zeros and keeps whole numbers whole`() {
        val text = TextReport.render(fractional)
        listOf(
            "BREAKS      a.m <= 6  value 10.17, margin -4.17",
            "HOLDS       a.use_pct >= 50  value 59.6, margin 9.6",
            "HOLDS       a.tiny <= 1  value 0, margin 1",
            "BREAKS      a.big <= 10000000000  value 12345678901.5, margin -2345678901.5",
        ).forEach { assertTrue(text.contains("  $it\n"), text) }
        assertFalse(text.contains("10.1732"), text)
        assertEquals("0.78", 0.775.display())
        assertEquals("0.78", 0.7849.display())
        assertEquals("0", (-0.001).display())
        assertEquals("-4.17", (-4.17320987654321).display())
        assertEquals("12", 12.0.display())
        assertEquals("1000000", 1e6.display())
    }

    private fun breaking(bound: Threshold, value: Double) = TextReport.render(
        run.copy(
            results = listOf(
                Evaluator.evaluate(
                    repo, pack("edge.v1", bound),
                    listOf(CheckResult(CheckId("m"), CheckOutcome(listOf(Measurement("v", value, "pct", Direction.HIGHER_IS_BETTER))), 1)),
                ),
            ),
        ),
    )

    @Test
    fun `a breaking value that rounds onto its bound is shown with the decimals that tell it apart, in both directions`() {
        val over = breaking(atMost("m", "v", 90.0), 90.004)
        assertTrue(over.contains("  BREAKS      m.v <= 90  value 90.004, margin -0.004\n"), over)
        val under = breaking(atLeast("m", "v", 90.0), 89.996)
        assertTrue(under.contains("  BREAKS      m.v >= 90  value 89.996, margin -0.004\n"), under)
        val finer = breaking(atMost("m", "v", 90.0), 90.00004)
        assertTrue(finer.contains("value 90.00004, margin -0.00004\n"), finer)
        // Past 15 decimals the value is shown exactly.
        val tiny = breaking(atMost("m", "v", 0.0), 1e-20)
        assertTrue(tiny.contains("value 0.00000000000000000001, margin -0.00000000000000000001\n"), tiny)
        // A breaking margin that shows is rounded as ever, and a holding one at the limit reads 0.
        assertTrue(breaking(atMost("m", "v", 90.0), 90.5).contains("value 90.5, margin -0.5\n"))
        assertTrue(breaking(atMost("m", "v", 90.0), 90.004).contains("BREAKS"))
        assertTrue(breaking(atMost("m", "v", 90.0), 90.0).contains("HOLDS       m.v <= 90  value 90, margin 0\n"))
        assertTrue(breaking(atMost("m", "v", 90.0), 89.999).contains("HOLDS       m.v <= 90  value 90, margin 0\n"))
    }

    @Test
    fun `a check tried on its own prints its measurements rounded too`() {
        val text = TextReport.renderCheck(repo, fractional.results.single().checks.single())
        assertTrue(text.contains("  m = 10.17 s\n  use_pct = 59.6 pct\n  tiny = 0 s\n"), text)
    }

    @Test
    fun `the json report keeps the exact values`() {
        val json = Json.parseToJsonElement(JsonReport.render(fractional)).jsonObject.getValue("results").jsonArray.single().jsonObject
        val first = json.getValue("thresholds").jsonArray[0].jsonObject
        assertEquals("10.17320987654321", first.getValue("value").toString())
        assertEquals((6.0 - 10.17320987654321).toString(), first.getValue("margin").toString())
        assertEquals("59.599999999999994", json.getValue("thresholds").jsonArray[1].jsonObject.getValue("value").toString())
    }

    private val sha = "0123456789abcdef0123456789abcdef01234567"

    @Test
    fun `the text report names the assessed commit after the repo, twelve characters of it, and a result without one reads as it did`() {
        val at = run.copy(results = listOf(run.results[0].copy(commit = sha), run.results[1]))
        val lines = TextReport.render(at).lines()
        assertTrue("hammurabi @ 0123456789ab  buildtime.v0  FAIL  score 50" in lines, lines.toString())
        assertTrue("hammurabi  tests.v1  ERROR  score 0" in lines, lines.toString())
        assertEquals(TextReport.render(run), TextReport.render(run.copy(results = run.results.map { it.copy(commit = null) })))
    }

    @Test
    fun `the json report gives each result its full commit, or null`() {
        val at = run.copy(results = listOf(run.results[0].copy(commit = sha), run.results[1]))
        val (first, second) = Json.parseToJsonElement(JsonReport.render(at)).jsonObject.getValue("results").jsonArray.map { it.jsonObject }
        assertEquals(sha, first.str("commit"))
        assertEquals("null", second.getValue("commit").toString())
        assertEquals("anubis.run.v3", Json.parseToJsonElement(JsonReport.render(at)).jsonObject.str("format"))
    }

    private val ratcheted = pack(
        "conv.v1",
        ratchet("s", "count"), ratchet("s", "up_pct"), ratchet("s", "fresh"), ratchet("s", "lost"), atMost("s", "unjustified", 0.0),
    )
    private val ratchetResults = CheckResult(
        CheckId("s"),
        CheckOutcome(
            listOf(
                Measurement("count", 12.0, "count", Direction.LOWER_IS_BETTER),
                Measurement("up_pct", 59.6, "pct", Direction.HIGHER_IS_BETTER),
                Measurement("fresh", 3.0, "count", Direction.LOWER_IS_BETTER),
                Measurement("unjustified", 0.0, "count", Direction.LOWER_IS_BETTER),
            ),
        ),
        1,
    )

    private fun ratchetRun(baselines: Baselines) = Run(
        RunId("anubis-20261206T180000Z-abc123"),
        "0.15.0",
        Instant.parse("2026-12-06T18:00:00Z"),
        Instant.parse("2026-12-06T18:00:01Z"),
        listOf(Evaluator.evaluate(repo, ratcheted, listOf(ratchetResults), baselines = baselines)),
    )

    private fun accepted(vararg values: Pair<String, Double>) = Baselines.Known(
        values.associate { (name, value) -> BaselineKey(repo.address, PackId("conv.v1"), MeasurementRef(CheckId("s"), name)) to value },
    )

    @Test
    fun `the text report shows a ratchet with its baseline and margin, or that it has none yet`() {
        val text = TextReport.render(ratchetRun(accepted("count" to 12.0, "up_pct" to 60.0, "lost" to 1.0)))
        listOf(
            "  HOLDS       s.count ratchet  value 12, baseline 12, margin 0\n",
            "  BREAKS      s.up_pct ratchet  value 59.6, baseline 60, margin -0.4\n",
            "  HOLDS       s.fresh ratchet  value 3, no baseline yet\n",
            "  UNMEASURED  s.lost ratchet  (no value)\n",
            "  HOLDS       s.unjustified <= 0  value 0, margin 0\n",
        ).forEach { assertTrue(text.contains(it), "$it in\n$text") }
        val over = TextReport.render(ratchetRun(accepted("count" to 11.99999)))
        assertTrue(over.contains("  BREAKS      s.count ratchet  value 12, baseline 11.99999, margin -0.00001\n"), over)
    }

    @Test
    fun `the text report says why a ratchet could not be judged when the baselines could not be read`() {
        val text = TextReport.render(ratchetRun(Baselines.Unreadable("the store is down")))
        assertTrue(text.contains("  UNMEASURED  s.count ratchet  (no baseline: the store is down)\n"), text)
        assertTrue(text.contains("  UNMEASURED  s.lost ratchet  (no value)\n"), text)
        assertTrue(text.contains("hammurabi  conv.v1  ERROR  score 20\n"), text)
    }

    @Test
    fun `the json report names the ratchet bound, with the baseline as its value or null without one`() {
        val json = Json.parseToJsonElement(JsonReport.render(ratchetRun(accepted("count" to 11.0)))).jsonObject
        val thresholds = json.getValue("results").jsonArray.single().jsonObject.getValue("thresholds").jsonArray.map { it.toString() }
        assertEquals(
            """{"measurement":"s.count","bound":{"kind":"RATCHET","value":11.0},"value":12.0,"margin":-1.0,"outcome":"BREAKS"}""",
            thresholds[0],
        )
        assertEquals(
            """{"measurement":"s.fresh","bound":{"kind":"RATCHET","value":null},"value":3.0,"margin":null,"outcome":"HOLDS"}""",
            thresholds[2],
        )
        assertEquals(
            """{"measurement":"s.unjustified","bound":{"kind":"AT_MOST","value":0.0},"value":0.0,"margin":0.0,"outcome":"HOLDS"}""",
            thresholds[4],
        )
    }

    private fun JsonObject.str(key: String) = getValue(key).jsonPrimitive.content
}
