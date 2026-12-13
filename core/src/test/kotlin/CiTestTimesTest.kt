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

    /** A class that started at [start] (a timestamp) and took [time] seconds. */
    private fun stamped(name: String, start: String, time: String, vararg tests: Pair<String, String>): String {
        val cases = tests.joinToString("") { """<testcase name="${it.first}" classname="$name" time="${it.second}"/>""" }
        return """<testsuite name="$name" timestamp="$start" time="$time">$cases</testsuite>"""
    }

    private val noTests = { id: Long -> artifact("TEST-z.Z.xml" to junit("z.Z", "0"), at = now.minusSeconds(id * 3600), id = id) }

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
                "LOW $files: the times are the median of 1 run(s): 7",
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
        assertEquals(1 + 1 + 10 + 1 + 1, told.size)
        assertEquals("MEDIUM $files: test a.A > t12 took 22 s, over 10 s", told[2])
        assertEquals("MEDIUM $files: test a.A > t3 took 13 s, over 10 s", told[11])
        assertEquals("MEDIUM $files: 2 more test(s) took over 10 s", told[12])
        assertEquals("LOW $files: class a.A took 200 s", told[13])
        assertEquals(setOf(Severity.MEDIUM), outcome.findings.drop(2).dropLast(1).map { it.severity }.toSet())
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
        assertEquals("test a.A > a b c took 1 s", outcome.findings[2].message)
    }

    /** An artifact of run [id], [hours] old, whose one class took [time] s and holds the tests [tests] (name to seconds). */
    private fun withTests(id: Long, hours: Long, time: String, vararg tests: Pair<String, String>) =
        artifact("test-results/test/TEST-a.A.xml" to junit("a.A", time, *tests), at = now.minusSeconds(hours * 3600), id = id)

    @Test
    fun `three runs measured give the median of each number, the newest run's findings and the newest run's age`() {
        val newest = withTests(9, 12, "30", "x" to "2", "y" to "1")
        val middle = withTests(8, 24, "20", "x" to "12", "y" to "1", "z" to "1")
        val oldest = withTests(7, 36, "9", "x" to "5", "y" to "1", "z" to "1", "w" to "1")
        val artifacts = FakeArtifacts(newest, listOf(middle, oldest))
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(
            mapOf(
                "slowest_test_s" to 5.0, "tests_over_10s" to 0.0, "slowest_class_s" to 20.0, "test_count" to 3.0,
                "classes_total_s" to 20.0, "artifact_age_days" to 0.5,
            ),
            outcome.numbers(),
        )
        assertEquals(listOf("recent $address $REPORTS_ARTIFACT", "download run 9", "download run 8", "download run 7"), artifacts.asked)
        val told = outcome.told()
        assertEquals(
            listOf(9, 8, 7).map { "LOW anubis-reports: measured from run $it" },
            told.take(3).map { it.substringBefore(" (commit") },
        )
        assertEquals("LOW $files: the times are the median of 3 run(s): 9, 8, 7", told[3])
        val newestOnly = listOf("LOW $files: test a.A > x took 2 s", "LOW $files: test a.A > y took 1 s", "LOW $files: class a.A took 30 s")
        assertEquals(newestOnly, told.drop(4))
    }

    @Test
    fun `two runs give the strict one of the middle values, the lower test count, and a run with no times or no test is not one`() {
        val low = withTests(9, 12, "3", "x" to "2")
        val high = withTests(7, 36, "30", "x" to "12", "y" to "12")
        val two = check(FakeArtifacts(low, listOf(high)))
        assertEquals(
            mapOf(
                "slowest_test_s" to 12.0, "tests_over_10s" to 2.0, "slowest_class_s" to 30.0, "test_count" to 1.0,
                "classes_total_s" to 30.0, "artifact_age_days" to 0.5,
            ),
            two.numbers(),
        )
        assertEquals("LOW $files: the times are the median of 2 run(s): 9, 7", two.told()[2])
        // The middle artifact holds no JUnit XML, the third holds a file with no test: only the newest and the last are measured.
        val docs = artifact("coverage-summary.json" to summary, at = now.minusSeconds(24 * 3600), id = 8)
        val gapped = check(FakeArtifacts(low, listOf(docs, high)))
        assertEquals(two.numbers(), gapped.numbers())
        val empty = check(FakeArtifacts(low, listOf(noTests(8), high)))
        assertEquals(two.numbers(), empty.numbers())
        assertEquals("LOW $files: the times are the median of 2 run(s): 9, 7", empty.told()[2])
    }

    @Test
    fun `a newest artifact with no test is passed over for an older one that has some`() {
        val outcome = check(FakeArtifacts(noTests(9), listOf(withTests(8, 24, "2", "x" to "1"))))
        assertEquals(1.0, outcome.numbers().getValue("slowest_test_s"))
        assertEquals(1.0, outcome.numbers().getValue("artifact_age_days"))
        assertEquals("LOW $files: the times are the median of 1 run(s): 8", outcome.told()[1])
    }

    @Test
    fun `a later artifact that fails after one was measured keeps what was read and says why the look stopped`() {
        val wire = object : CiArtifacts by FakeArtifacts(ci = "fake-ci") {
            override fun recent(address: String, name: String) = sequence {
                yield(withTests(9, 12, "3", "x" to "2"))
                yield(withTests(8, 24, "20", "x" to "7"))
                throw CiArtifactsException("GitHub answered 502 for /x")
            }
        }
        val outcome = CiTestTimes(CiReports(wire), clock).run(CheckContext(repo))
        assertNull(outcome.error)
        assertEquals(7.0, outcome.numbers().getValue("slowest_test_s"))
        assertEquals("LOW $files: the times are the median of 2 run(s): 9, 8", outcome.told()[2])
        assertEquals("LOW anubis-reports: the look through older artifacts stopped: GitHub answered 502 for /x", outcome.told().last())
        val broken = check(FakeArtifacts(withTests(9, 12, "3", "x" to "2"), listOf(artifact("TEST-a.A.xml" to "<testsuite/>", id = 8))))
        assertNull(broken.error)
        assertEquals(2.0, broken.numbers().getValue("slowest_test_s"))
        assertEquals("LOW anubis-reports: the look through older artifacts stopped: ${JUnitReport.PROBLEM}", broken.told().last())
        val none = check(FakeArtifacts(noTests(9), listOf(artifact("TEST-a.A.xml" to "<testsuite/>", id = 8))))
        assertEquals(mapOf("test_count" to 0.0, "artifact_age_days" to 0.375), none.numbers())
        assertEquals("LOW anubis-reports: the look through older artifacts stopped: ${JUnitReport.PROBLEM}", none.told().last())
    }

    @Test
    fun `the first test of a JVM is left out of the bars, shown as jvm_first_test_s and told in a finding of the newest run`() {
        // Run 9: a.A opens the JVM (its 20 s test is the first), b.B starts after it ended and reuses it (its 11 s test counts).
        val cold = stamped("a.A", "2026-12-12T11:00:00.000Z", "20.5", "boot" to "20", "x" to "0.5")
        val warm = stamped("b.B", "2026-12-12T11:00:21.000Z", "3", "y" to "11", "z" to "2")
        val newest = artifact("test-results/test/TEST-a.A.xml" to cold, "test-results/test/TEST-b.B.xml" to warm, id = 9)
        // Run 8: every test is a JVM's first, so no test is left for the bars. Run 7 has no timestamp: it has no first test of a JVM.
        val only = artifact("TEST-c.C.xml" to stamped("c.C", "2026-12-12T11:00:00.000Z", "26", "boot" to "25"), id = 8)
        val bare = artifact("TEST-d.D.xml" to junit("d.D", "1", "x" to "1"), id = 7)
        val outcome = check(FakeArtifacts(newest, listOf(only, bare)))
        assertEquals(
            mapOf(
                "slowest_test_s" to 1.0, "tests_over_10s" to 0.0, "slowest_class_s" to 20.5, "test_count" to 1.0,
                "classes_total_s" to 23.5, "jvm_first_test_s" to 25.0, "artifact_age_days" to 1.5,
            ),
            outcome.numbers(),
        )
        assertEquals(
            Measurement("jvm_first_test_s", 25.0, "s", Direction.LOWER_IS_BETTER),
            outcome.measurements.single { it.name == "jvm_first_test_s" },
        )
        assertEquals(
            listOf("LOW $files: test a.A > boot took 20 s, the first test of its JVM: it carries the JVM's start and is held to no bar"),
            outcome.told().filter { it.contains("first test of its JVM") },
        )
        // The newest run alone: its own numbers, with 11 s over the ceiling, and no JVM-first measurement from a run with none.
        val alone = check(FakeArtifacts(newest))
        assertEquals(11.0, alone.numbers().getValue("slowest_test_s"))
        assertEquals(1.0, alone.numbers().getValue("tests_over_10s"))
        assertEquals(20.0, alone.numbers().getValue("jvm_first_test_s"))
        assertNull(check(FakeArtifacts(bare)).numbers()["jvm_first_test_s"])
    }

    @Test
    fun `the check declares its id, its kind and what it measures`() {
        val check = CiTestTimes(CiReports(FakeArtifacts()), clock)
        assertEquals("test-times", check.id.value)
        assertEquals(CheckKind.TOOL, check.kind)
        assertEquals(
            setOf(
                "slowest_test_s", "tests_over_10s", "slowest_class_s", "test_count", "classes_total_s", "jvm_first_test_s",
                "artifact_age_days",
            ),
            check.measures,
        )
        assertEquals(CiTestTimes.ID, check.id)
    }
}
