package ch.nokillswit.anubis

import ch.nokillswit.anubis.checks.CiCoverage
import ch.nokillswit.anubis.checks.CiTestTimes
import ch.nokillswit.anubis.ci.CiArtifact
import ch.nokillswit.anubis.ci.CiArtifacts
import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.REPORTS_ARTIFACT
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Provenance
import ch.nokillswit.anubis.model.RepoRef
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CiCoverageTest {
    private val now = Instant.parse("2026-12-12T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)
    private val address = "https://github.com/liveweird/hammurabi"
    private val repo = RepoRef.of(address)
    private val provenance = Provenance("github-actions-artifact", "anubis-reports-1")

    private val kover = """<?xml version="1.0"?><!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd"><report name="x">
        |<counter type="BRANCH" missed="1" covered="3"/><counter type="LINE" missed="10" covered="90"/></report>
    """.trimMargin()
    private val summary = """{"total":{"lines":{"total":10,"covered":5,"pct":50},"branches":{"total":4,"covered":1,"pct":25}}}"""

    private fun artifact(vararg files: Pair<String, String>, at: Instant = now.minusSeconds(36 * 3600), id: Long = 7) =
        CiArtifact(FakeArtifacts.run(at, id), FakeArtifacts.zip(linkedMapOf(*files)))

    private val webOnly = "coverage-summary.json" to summary

    private fun check(artifacts: FakeArtifacts) = CiCoverage(CiReports(artifacts), clock).run(CheckContext(repo))

    private fun CheckOutcome.numbers() = measurements.associate { it.name to it.value }

    @Test
    fun `both halves of a run's artifact are measured, and the age and the run are told`() {
        val both = artifact("reports/kover/report.xml" to kover, "coverage-summary.json" to summary)
        val artifacts = FakeArtifacts(both, ci = "github-actions")
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(
            mapOf(
                "jvm_line_pct" to 90.0, "jvm_branch_pct" to 75.0, "web_line_pct" to 50.0, "web_branch_pct" to 25.0,
                "artifact_age_days" to 1.5,
            ),
            outcome.numbers(),
        )
        assertEquals(provenance, outcome.provenance)
        assertEquals(listOf("recent https://github.com/liveweird/hammurabi $REPORTS_ARTIFACT", "download run 7"), artifacts.asked)
        val finding = outcome.findings.single()
        assertEquals("anubis-reports", finding.path)
        assertEquals(
            "measured from run 7 (commit 0123456789ab, uploaded 2026-12-11T00:00:00Z, 1.5 days ago): " +
                "https://github.com/liveweird/x/actions/runs/7",
            finding.message,
        )
    }

    @Test
    fun `a half the newest artifact lacks is read from the next one that has it, and the age is the older artifact's`() {
        // A docs-only run (web only, half a day old) after a full one (three days old), then one that must not be read at all.
        val docs = artifact(webOnly, at = now.minusSeconds(12 * 3600), id = 9)
        val full = artifact("kover/report.xml" to kover, "coverage-summary.json" to "{}", at = now.minusSeconds(72 * 3600), id = 8)
        val never = artifact("a/kover/report.xml" to kover, "b/kover/report.xml" to kover, id = 6)
        val artifacts = FakeArtifacts(docs, listOf(full, never))
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(
            mapOf(
                "jvm_line_pct" to 90.0, "jvm_branch_pct" to 75.0, "web_line_pct" to 50.0, "web_branch_pct" to 25.0,
                "artifact_age_days" to 3.0,
            ),
            outcome.numbers(),
        )
        // The web half is the newest run's, not the full one's (whose summary is not even valid, and is never read); the third
        // artifact is never downloaded, nor read for its two reports, as both halves are found.
        assertEquals(listOf("recent $address $REPORTS_ARTIFACT", "download run 9", "download run 8"), artifacts.asked)
        assertEquals(
            listOf(
                "the JVM coverage measured from run 8 (commit 0123456789ab, uploaded 2026-12-09T12:00:00Z, 3.0 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/8",
                "the web coverage measured from run 9 (commit 0123456789ab, uploaded 2026-12-12T00:00:00Z, 0.5 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/9",
            ),
            outcome.findings.map { it.message },
        )
    }

    @Test
    fun `the newest artifact may hold the JVM half only, and the web half is read from the one before it`() {
        val jvm = artifact("kover/report.xml" to kover, at = now.minusSeconds(24 * 3600), id = 9)
        val web = artifact(webOnly, at = now.minusSeconds(48 * 3600), id = 8)
        val artifacts = FakeArtifacts(jvm, listOf(web))
        val outcome = check(artifacts)
        assertEquals(
            mapOf(
                "jvm_line_pct" to 90.0, "jvm_branch_pct" to 75.0, "web_line_pct" to 50.0, "web_branch_pct" to 25.0,
                "artifact_age_days" to 2.0,
            ),
            outcome.numbers(),
        )
        assertEquals(listOf("recent $address $REPORTS_ARTIFACT", "download run 9", "download run 8"), artifacts.asked)
        assertTrue(outcome.findings.map { it.message }.all { it.startsWith("the ") }, outcome.findings.toString())
    }

    @Test
    fun `at most three artifacts are downloaded, and a half none of them holds is not measured`() {
        val docs = { id: Long -> artifact(webOnly, at = now.minus(Duration.ofDays(id)), id = id) }
        val artifacts = FakeArtifacts(docs(9), listOf(docs(8), docs(7), docs(6), docs(5)))
        val outcome = check(artifacts)
        assertNull(outcome.error)
        assertEquals(listOf("download run 9", "download run 8", "download run 7"), artifacts.asked.drop(1))
        assertEquals(setOf("web_line_pct", "web_branch_pct", "artifact_age_days"), outcome.numbers().keys)
        assertEquals(
            listOf(
                "measured from run 9 (commit 0123456789ab, uploaded 2026-12-03T12:00:00Z, 9.0 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/9",
                "none of the 3 newest artifacts (runs 9, 8, 7) holds kover/report.xml: the JVM coverage is not measured",
            ),
            outcome.findings.map { it.message },
        )
    }

    @Test
    fun `a half that is not in the artifact is not measured and never 0, and a finding says which`() {
        val webOnly = check(FakeArtifacts(artifact("coverage-summary.json" to summary)))
        assertEquals(setOf("web_line_pct", "web_branch_pct", "artifact_age_days"), webOnly.numbers().keys)
        assertEquals(
            listOf("the artifact of run 7 holds no kover/report.xml: the JVM coverage is not measured"),
            webOnly.findings.drop(1).map { it.message },
        )
        val jvmOnly = check(FakeArtifacts(artifact("kover/report.xml" to kover)))
        assertEquals(setOf("jvm_line_pct", "jvm_branch_pct", "artifact_age_days"), jvmOnly.numbers().keys)
        assertEquals(
            listOf("the artifact of run 7 holds no coverage-summary.json: the web coverage is not measured"),
            jvmOnly.findings.drop(1).map { it.message },
        )
        val neither = check(FakeArtifacts(artifact("test-results/test/TEST-a.xml" to "<testsuite/>")))
        assertNull(neither.error)
        assertEquals(setOf("artifact_age_days"), neither.numbers().keys)
        assertEquals(3, neither.findings.size)
    }

    @Test
    fun `a kind with nothing to count is not measured, and a report with no branches counter has no branch share`() {
        val nothing = """<report><counter type="LINE" missed="0" covered="0"/></report>"""
        val lines = """{"total":{"lines":{"total":2,"covered":2}}}"""
        val outcome = check(FakeArtifacts(artifact("kover/report.xml" to nothing, "coverage-summary.json" to lines)))
        assertEquals(setOf("web_line_pct", "artifact_age_days"), outcome.numbers().keys)
        assertEquals(
            listOf(
                "kover/report.xml states no lines to count: jvm_line_pct is not measured",
                "kover/report.xml states no branches to count: jvm_branch_pct is not measured",
                "coverage-summary.json states no branches to count: web_branch_pct is not measured",
            ),
            outcome.findings.drop(1).map { it.message },
        )
    }

    @Test
    fun `an artifact from the future has the age 0`() {
        val outcome = check(FakeArtifacts(artifact("coverage-summary.json" to summary, at = now.plusSeconds(3600))))
        assertEquals(0.0, outcome.numbers().getValue("artifact_age_days"))
        assertTrue(outcome.findings.first().message.contains("0.0 days ago"))
    }

    @Test
    fun `a repo with no artifact, a CI that does not serve it, or a CI that fails is an ERROR with the constant text, never a pass`() {
        assertEquals(
            "no successful default-branch run has an anubis-reports artifact",
            check(FakeArtifacts()).error,
        )
        val unserved = check(FakeArtifacts(serving = false))
        assertEquals("https://github.com/liveweird/hammurabi is not a repo of a CI Anubis reads artifacts from", unserved.error)
        assertEquals(emptyList(), unserved.measurements)
        assertEquals(provenance.copy(source = "fake-ci-artifact"), unserved.provenance)
        assertEquals("GitHub answered 503 for /x", check(FakeArtifacts(failure = "GitHub answered 503 for /x")).error)
    }

    @Test
    fun `a zip over its bounds, an invalid report and a second report or summary are an ERROR naming what is wrong`() {
        val noZip = FakeArtifacts(CiArtifact(FakeArtifacts.run(now), "nope".toByteArray()))
        assertEquals("the artifact is not a readable zip", check(noZip).error)
        assertEquals(
            "the Kover report in the artifact is not a valid JaCoCo-format report",
            check(FakeArtifacts(artifact("kover/report.xml" to "<report>"))).error,
        )
        assertEquals(
            "the coverage summary in the artifact is not a valid vitest coverage-summary.json",
            check(FakeArtifacts(artifact("coverage-summary.json" to "{}"))).error,
        )
        assertEquals(
            "the artifact holds a second Kover report (kover/report.xml), the contract is one",
            check(FakeArtifacts(artifact("a/kover/report.xml" to kover, "b/kover/report.xml" to kover))).error,
        )
        val three = artifact("a/coverage-summary.json" to summary, "b/coverage-summary.json" to summary, "coverage-summary.json" to summary)
        assertEquals(
            "the artifact holds a second coverage summary (coverage-summary.json), the contract is one",
            check(FakeArtifacts(three)).error,
        )
    }

    @Test
    fun `an older artifact that fails after one was read leaves what was read, and a finding says why the look stopped`() {
        val docs = artifact(webOnly, at = now.minusSeconds(12 * 3600), id = 9)
        val broken = CiArtifact(FakeArtifacts.run(now.minusSeconds(72 * 3600), 8), "nope".toByteArray())
        val outcome = check(FakeArtifacts(docs, listOf(broken)))
        assertNull(outcome.error)
        assertEquals(mapOf("web_line_pct" to 50.0, "web_branch_pct" to 25.0, "artifact_age_days" to 0.5), outcome.numbers())
        assertEquals(
            listOf(
                "measured from run 9 (commit 0123456789ab, uploaded 2026-12-12T00:00:00Z, 0.5 days ago): " +
                    "https://github.com/liveweird/x/actions/runs/9",
                "the artifact of run 9 holds no kover/report.xml: the JVM coverage is not measured",
                "the look through older artifacts stopped: the artifact is not a readable zip",
            ),
            outcome.findings.map { it.message },
        )
        // The same when it is the CI that fails on the way to the next artifact, and when nothing was found in the first.
        val wire = object : CiArtifacts by FakeArtifacts(ci = "github-actions") {
            override fun recent(address: String, name: String) = sequence {
                yield(artifact("test-results/test/TEST-a.xml" to "<testsuite/>", id = 9))
                throw CiArtifactsException("GitHub answered 502 for /x")
            }
        }
        val cut = CiCoverage(CiReports(wire), clock).run(CheckContext(repo))
        assertNull(cut.error)
        assertEquals(setOf("artifact_age_days"), cut.numbers().keys)
        assertEquals("the look through older artifacts stopped: GitHub answered 502 for /x", cut.findings.last().message)
    }

    @Test
    fun `an older artifact is taken whole or not at all, and the first artifact failing is the check's failure`() {
        val jvmOnly = artifact("kover/report.xml" to kover, id = 9)
        val halfGood = CiArtifact(
            FakeArtifacts.run(now.minusSeconds(72 * 3600), 8),
            FakeArtifacts.zip(linkedMapOf("kover/report.xml" to kover, "coverage-summary.json" to "{}")),
        )
        val outcome = check(FakeArtifacts(artifact("test-results/test/TEST-a.xml" to "<testsuite/>", id = 9), listOf(halfGood)))
        assertNull(outcome.error)
        assertEquals(setOf("artifact_age_days"), outcome.numbers().keys, "the valid report of an artifact that failed is not used")
        assertTrue(outcome.findings.last().message.startsWith("the look through older artifacts stopped: the coverage summary"))
        // With the JVM half in hand, the older artifact's bad summary is a stop, not the first artifact's failure.
        val kept = check(FakeArtifacts(jvmOnly, listOf(halfGood)))
        assertEquals(setOf("jvm_line_pct", "jvm_branch_pct", "artifact_age_days"), kept.numbers().keys)
        val first = check(FakeArtifacts(CiArtifact(FakeArtifacts.run(now), "nope".toByteArray()), listOf(jvmOnly)))
        assertEquals("the artifact is not a readable zip", first.error)
    }

    @Test
    fun `an artifact whose TEST-xml is not valid still gives both halves of its coverage`() {
        val bad = artifact(
            "kover/report.xml" to kover, "coverage-summary.json" to summary, "test-results/test/TEST-a.xml" to "<testsuite/>",
        )
        val outcome = check(FakeArtifacts(bad))
        assertNull(outcome.error)
        assertEquals(
            mapOf(
                "jvm_line_pct" to 90.0, "jvm_branch_pct" to 75.0, "web_line_pct" to 50.0, "web_branch_pct" to 25.0,
                "artifact_age_days" to 1.5,
            ),
            outcome.numbers(),
        )
    }

    @Test
    fun `a JUnit file the JDK's parser throws something odd for costs the times and never the coverage, in any artifact`() {
        // The audit's file: the JDK throws a MissingResourceException, not an XMLStreamException, for a control character in the DOCTYPE.
        val odd = "<!DOCTYPE testsuite [\u0001]><testsuite name=\"s\" time=\"1\"/>"
        val junit = "test-results/test/TEST-a.A.xml" to odd
        val newest = artifact("kover/report.xml" to kover, junit, at = now.minusSeconds(12 * 3600), id = 9)
        val older = artifact(webOnly, junit, at = now.minusSeconds(72 * 3600), id = 8)
        val reports = CiReports(FakeArtifacts(newest, listOf(older)))
        val outcome = CiCoverage(reports, clock).run(CheckContext(repo))
        assertNull(outcome.error)
        assertEquals(
            mapOf(
                "jvm_line_pct" to 90.0, "jvm_branch_pct" to 75.0, "web_line_pct" to 50.0, "web_branch_pct" to 25.0,
                "artifact_age_days" to 3.0,
            ),
            outcome.numbers(),
        )
        // And the other way round: the times of the same artifacts are the constant refusal, and the coverage is read again from the memo.
        val times = CiTestTimes(reports, clock).run(CheckContext(repo))
        assertEquals(JUnitReport.PROBLEM, times.error)
        assertEquals(outcome.numbers(), CiCoverage(reports, clock).run(CheckContext(repo)).numbers())
    }

    @Test
    fun `the check declares what it measures`() {
        val check = CiCoverage(CiReports(FakeArtifacts()), clock)
        assertEquals("coverage", check.id.value)
        assertEquals(CiCoverage.ID, check.id)
        assertEquals(
            setOf("jvm_line_pct", "jvm_branch_pct", "web_line_pct", "web_branch_pct", "artifact_age_days"),
            check.measures,
        )
    }
}
