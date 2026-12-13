package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiTestTimes
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import ch.nokillswit.anubis.model.Severity
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CiTestTimesTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val address = "https://github.com/liveweird/hammurabi"
    private val repo = RepoRef.of(address)
    private val provenance = Provenance("fake-ci-artifact", "anubis-reports-1")
    private val summary = """{"total":{"lines":{"total":10,"covered":5}}}"""
    private val files = "TEST-*.xml"

    private fun artifact(vararg entries: Pair<String, String>, at: Instant = now.minusSeconds(36 * 3600), id: Long = 7) =
        CiArtifact(FakeArtifacts.run(at, id), FakeArtifacts.zip(linkedMapOf(*entries)))

    private fun junit(name: String, time: String, vararg tests: Pair<String, String>): String {
        val cases = tests.joinToString("") { """<testcase name="${it.first}" classname="$name" time="${it.second}"/>""" }
        return """<testsuite name="$name" time="$time">$cases</testsuite>"""
    }

    private fun check(artifacts: FakeArtifacts) = CiTestTimes(CiReports(artifacts), clock).run(CheckContext(repo))

    private fun CheckOutcome.numbers() = measurements.associate { it.name to it.value }

    private fun CheckOutcome.told() = findings.map { "${it.severity} ${it.path}: ${it.message}" }

    private val noTimes = artifact("coverage-summary.json" to summary)

    @Test
    fun `the times of one artifact are measured, summed over its directories, and the run and the age are told`() {
        val one = artifact(
            "test-results/test/TEST-a.A.xml" to junit("a.A", "4.5", "x" to "3.0", "y" to "1.5"),
            "test-results/planTest/TEST-b.B.xml" to junit("b.B", "0.25", "z" to "0.25"),
        )
        val artifacts = FakeArtifacts(one)
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(provenance, outcome.provenance)
        assertEquals(
            listOf(
                Measurement("slowest_test_s", 3.0, "s", Direction.LOWER_IS_BETTER),
                Measurement("tests_over_10s", 0.0, "count", Direction.LOWER_IS_BETTER),
                Measurement("slowest_class_s", 4.5, "s", Direction.LOWER_IS_BETTER),
                Measurement("test_count", 3.0, "count", Direction.HIGHER_IS_BETTER),
                Measurement("classes_total_s", 4.75, "s", Direction.LOWER_IS_BETTER),
                Measurement("artifact_age_days", 1.5, "days", Direction.LOWER_IS_BETTER),
            ),
            outcome.measurements,
        )
        assertEquals(
            listOf(
                "LOW anubis-reports: measured from run 7 (commit 0123456789ab, uploaded 2026-12-11T00:00:00Z, 1.5 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/7",
                "LOW $files: test a.A > x took 3 s",
                "LOW $files: test a.A > y took 1.5 s",
                "LOW $files: test b.B > z took 0.25 s",
                "LOW $files: class a.A took 4.5 s",
                "LOW $files: class b.B took 0.25 s",
            ),
            outcome.told(),
        )
        assertEquals(listOf("recent $address $REPORTS_ARTIFACT", "download run 7"), artifacts.asked)
    }

    @Test
    fun `twelve tests over 10 s give the ten slowest as MEDIUM findings and the two more`() {
        val tests = (1..12).map { "t$it" to "${10 + it}" }.toTypedArray()
        val outcome = check(FakeArtifacts(artifact("TEST-a.A.xml" to junit("a.A", "200", *tests))))
        assertEquals(12.0, outcome.numbers().getValue("tests_over_10s"))
        assertEquals(22.0, outcome.numbers().getValue("slowest_test_s"))
        val told = outcome.told()
        assertEquals(1 + 10 + 1 + 1, told.size)
        assertEquals("MEDIUM $files: test a.A > t12 took 22 s, over 10 s", told[1])
        assertEquals("MEDIUM $files: test a.A > t3 took 13 s, over 10 s", told[10])
        assertEquals("MEDIUM $files: 2 more test(s) took over 10 s", told[11])
        assertEquals("LOW $files: class a.A took 200 s", told[12])
        assertEquals(setOf(Severity.MEDIUM), outcome.findings.drop(1).dropLast(1).map { it.severity }.toSet())
    }

    @Test
    fun `an artifact with no TEST-xml is passed over for the one before it, and the age is the older one's`() {
        val docs = artifact("coverage-summary.json" to summary, at = now.minusSeconds(12 * 3600), id = 9)
        val full = artifact("test-results/test/TEST-a.A.xml" to junit("a.A", "1", "x" to "1"), at = now.minusSeconds(72 * 3600), id = 8)
        val artifacts = FakeArtifacts(docs, listOf(full))
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(3.0, outcome.numbers().getValue("artifact_age_days"))
        assertEquals(1.0, outcome.numbers().getValue("test_count"))
        assertEquals(listOf("recent $address $REPORTS_ARTIFACT", "download run 9", "download run 8"), artifacts.asked)
        assertEquals(
            "measured from run 8 (commit 0123456789ab, uploaded 2026-12-09T12:00:00Z, 3.0 days ago): " +
                "https://github.com/liveweird/x/actions/runs/8",
            outcome.findings.first().message,
        )
    }

    @Test
    fun `an artifact with none, and three with none, measure the age alone`() {
        val one = check(FakeArtifacts(noTimes))
        assertNull(one.error)
        assertEquals(mapOf("artifact_age_days" to 1.5), one.numbers())
        assertEquals("the artifact of run 7 holds no $files: the test times are not measured", one.findings.last().message)
        assertEquals(2, one.findings.size)
        val docs = { id: Long -> artifact("coverage-summary.json" to summary, at = now.minusSeconds(id * 3600), id = id) }
        val three = check(FakeArtifacts(docs(9), listOf(docs(8), docs(7), docs(6))))
        assertEquals(mapOf("artifact_age_days" to 0.375), three.numbers())
        assertEquals(
            listOf(
                "measured from run 9 (commit 0123456789ab, uploaded 2026-12-12T03:00:00Z, 0.4 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/9",
                "none of the 3 newest artifacts (runs 9, 8, 7) holds $files: the test times are not measured",
            ),
            three.findings.map { it.message },
        )
    }

    @Test
    fun `a file with a suite and no test counts no test and measures no time`() {
        val outcome = check(FakeArtifacts(artifact("TEST-a.A.xml" to junit("a.A", "0"))))
        assertNull(outcome.error)
        assertEquals(
            listOf(
                Measurement("test_count", 0.0, "count", Direction.HIGHER_IS_BETTER),
                Measurement("artifact_age_days", 1.5, "days", Direction.LOWER_IS_BETTER),
            ),
            outcome.measurements,
        )
        assertEquals("the $files files of run 7 hold no test: the test times are not measured", outcome.findings.last().message)
        assertEquals(2, outcome.findings.size)
    }

    @Test
    fun `a JUnit file that is not valid is the ERROR in the newest artifact, and stops the look in an older one`() {
        val bad = { id: Long -> artifact("TEST-a.A.xml" to "<testsuite/>", id = id) }
        assertEquals(JUnitReport.PROBLEM, check(FakeArtifacts(bad(9), listOf(noTimes))).error)
        val older = check(FakeArtifacts(artifact("coverage-summary.json" to summary, id = 9), listOf(bad(8), noTimes)))
        assertNull(older.error)
        assertEquals(setOf("artifact_age_days"), older.numbers().keys)
        assertEquals("the look through older artifacts stopped: ${JUnitReport.PROBLEM}", older.findings.last().message)
        assertEquals(
            "the artifact of run 9 holds no $files: the test times are not measured",
            older.findings[1].message,
        )
    }

    @Test
    fun `no artifact, a CI that does not serve the repo and a CI that fails are an ERROR with constant text, never a pass`() {
        assertEquals("no successful default-branch run has an anubis-reports artifact", check(FakeArtifacts()).error)
        val unserved = check(FakeArtifacts(serving = false))
        assertEquals("https://github.com/liveweird/hammurabi is not a repo of a CI Anubis reads artifacts from", unserved.error)
        assertEquals(emptyList(), unserved.measurements)
        assertEquals(provenance, unserved.provenance)
        assertEquals("GitHub answered 503 for /x", check(FakeArtifacts(failure = "GitHub answered 503 for /x")).error)
        val noZip = FakeArtifacts(CiArtifact(FakeArtifacts.run(now), "nope".toByteArray()))
        assertEquals("the artifact is not a readable zip", check(noZip).error)
    }

    @Test
    fun `a CI that fails after an artifact with no JUnit XML leaves the age and says why the look stopped`() {
        val wire = object : CiArtifacts by FakeArtifacts(ci = "fake-ci") {
            override fun recent(address: String, name: String) = sequence {
                yield(noTimes)
                throw CiArtifactsException("GitHub answered 502 for /x")
            }
        }
        val outcome = CiTestTimes(CiReports(wire), clock).run(CheckContext(repo))
        assertNull(outcome.error)
        assertEquals(setOf("artifact_age_days"), outcome.numbers().keys)
        assertEquals("the look through older artifacts stopped: GitHub answered 502 for /x", outcome.findings.last().message)
    }

    @Test
    fun `an artifact from the future has the age 0`() {
        val future = artifact("TEST-a.A.xml" to junit("a.A", "1", "x" to "1"), at = now.plusSeconds(3600))
        val outcome = check(FakeArtifacts(future))
        assertEquals(0.0, outcome.numbers().getValue("artifact_age_days"))
        assertEquals(true, outcome.findings.first().message.contains("0.0 days ago"))
    }

    @Test
    fun `a test name with a line break and a bidirectional control is made plain in its finding`() {
        val outcome = check(FakeArtifacts(artifact("TEST-a.A.xml" to junit("a.A", "1", "a&#10;b&#x202E;c" to "1"))))
        assertEquals("test a.A > a b c took 1 s", outcome.findings[1].message)
    }

    @Test
    fun `the check declares its id, its kind and what it measures`() {
        val check = CiTestTimes(CiReports(FakeArtifacts()), clock)
        assertEquals("test-times", check.id.value)
        assertEquals(CheckKind.TOOL, check.kind)
        assertEquals(
            setOf("slowest_test_s", "tests_over_10s", "slowest_class_s", "test_count", "classes_total_s", "artifact_age_days"),
            check.measures,
        )
        assertEquals(CiTestTimes.ID, check.id)
    }
}
