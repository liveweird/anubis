package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.CiReports
import ch.nokillswit.anubis.ci.CiRun
import ch.nokillswit.anubis.ci.TestTimes
import ch.nokillswit.anubis.model.Check
import ch.nokillswit.anubis.model.CheckContext
import ch.nokillswit.anubis.model.CheckId
import ch.nokillswit.anubis.model.CheckKind
import ch.nokillswit.anubis.model.CheckOutcome
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.plain
import java.time.Clock

/**
 * How long a repo's tests take (DESIGN.md M2-4b), read from the JUnit XML (`TEST-*.xml`, as Gradle writes it, summed over every
 * directory of the zip) of the artifact `anubis-reports` that the repo's own CI uploads, from its successful default-branch push
 * runs ([CiReports]: each artifact is downloaded once a run, for this check and `coverage` together; never a pull request's, never
 * built or run by Anubis). JVM tests only for now: only Gradle's half writes JUnit XML.
 *
 * JUnit XML records no time-out and no pilot sets one per test, so how near a test came to its time-out cannot be measured: a test's
 * own time is held to a fixed ceiling ([TestTimes.SLOW_SECONDS], in the name `tests_over_10s`) instead, and a job's time-out stays
 * with `ci-job-times`. Measurements: `slowest_test_s`, `tests_over_10s` (strictly over), `slowest_class_s`, `test_count`,
 * `classes_total_s` (the sum of the classes' times, not wall-clock time) and `artifact_age_days`. Findings: the run, the
 * [TestTimes.TOP_TESTS] slowest tests (`MEDIUM` when over the ceiling, and how many more are over it) and the
 * [TestTimes.TOP_CLASSES] slowest classes.
 *
 * The times come from the newest of the (at most [CiReports.MAX_DOWNLOADS]) newest artifacts that holds a `TEST-*.xml`: a docs-only
 * run uploads none. When none does, or the files hold no test, the times are NOT MEASURED: left out, never 0, and a finding says
 * so (a pack with a bar on them is an `ERROR`, never a pass). A repo with no artifact at all, a zip over its bounds, a `TEST-*.xml`
 * that is not valid (or over 4 MiB), or more than 200,000 tests is an `ERROR`, never a silent pass; unless the failure is of an
 * artifact after the first and something was looked at: that ends the look there and a finding says why it stopped.
 */
class CiTestTimes(private val reports: CiReports, private val clock: Clock) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures =
        setOf("slowest_test_s", "tests_over_10s", "slowest_class_s", "test_count", "classes_total_s", "artifact_age_days")

    private val provenance get() = ReportsArtifact.provenance(reports.ci)

    override fun run(context: CheckContext): CheckOutcome {
        val address = context.repo.address
        if (!reports.serves(address)) return CheckOutcome.failed(ReportsArtifact.notServed(address), provenance)
        return try {
            measure(look(address))
        } catch (e: CiArtifactsException) {
            CheckOutcome.failed(e.message, provenance)
        }
    }

    /** The artifacts looked at, newest first, the one whose files hold the tests (when there is one) and why the look stopped. */
    private class Looked(val runs: MutableList<CiRun> = mutableListOf(), var found: Found? = null, var stopped: String? = null)

    private class Found(val run: CiRun, val times: TestTimes)

    private fun look(address: String): Looked {
        val looked = Looked()
        try {
            for (artifact in reports.recent(address)) {
                val times = artifact.testTimes()
                looked.runs += artifact.run
                if (times != null) {
                    looked.found = Found(artifact.run, times)
                    break
                }
            }
        } catch (e: CiArtifactsException) {
            // The first artifact failing is the check's failure; a later, older one failing leaves what was looked at, said in a finding.
            if (looked.runs.isEmpty()) throw e
            looked.stopped = e.message
        }
        if (looked.runs.isEmpty()) throw CiArtifactsException(ReportsArtifact.NONE)
        return looked
    }

    private fun measure(looked: Looked): CheckOutcome {
        val found = looked.found
        val run = if (found == null) looked.runs.first() else found.run
        val age = ReportsArtifact.ageDays(run, clock)
        val told = ReportsArtifact.measuredFrom(run, age, "")
        return when {
            found == null -> {
                val none = "${ReportsArtifact.holdsNo(looked.runs, FILES)}: $NOT_MEASURED"
                val cut = looked.stopped?.let(ReportsArtifact::stopped)
                outcome(listOf(ReportsArtifact.age(age)), listOfNotNull(told, finding(Severity.LOW, none), cut))
            }
            found.times.tests == 0 -> {
                val none = "the $FILES files of run ${run.id} hold no test: $NOT_MEASURED"
                outcome(listOf(count(0), ReportsArtifact.age(age)), listOf(told, finding(Severity.LOW, none)))
            }
            else -> outcome(measurements(found.times) + ReportsArtifact.age(age), listOf(told) + findings(found.times))
        }
    }

    private fun outcome(measurements: List<Measurement>, findings: List<Finding>) = CheckOutcome(measurements, findings, provenance)

    private fun measurements(times: TestTimes) = listOf(
        seconds("slowest_test_s", times.slowestTests.first().millis),
        Measurement("tests_over_10s", times.over.toDouble(), COUNT, Direction.LOWER_IS_BETTER),
        seconds("slowest_class_s", times.slowestClasses.first().millis),
        count(times.tests),
        seconds("classes_total_s", times.classMillis),
    )

    private fun seconds(name: String, millis: Long) = Measurement(name, millis / MILLIS_PER_SECOND, "s", Direction.LOWER_IS_BETTER)

    private fun count(tests: Int) = Measurement("test_count", tests.toDouble(), COUNT, Direction.HIGHER_IS_BETTER)

    private fun findings(times: TestTimes): List<Finding> {
        val tests = times.slowestTests.map {
            val took = "test ${it.name} took ${took(it.millis)}"
            if (it.millis > TestTimes.SLOW_MILLIS) {
                finding(Severity.MEDIUM, "$took, over ${TestTimes.SLOW_SECONDS} s")
            } else {
                finding(Severity.LOW, took)
            }
        }
        val more = times.over - times.slowestTests.count { it.millis > TestTimes.SLOW_MILLIS }
        val rest = listOfNotNull(
            if (more > 0) finding(Severity.MEDIUM, "$more more test(s) took over ${TestTimes.SLOW_SECONDS} s") else null,
        )
        return tests + rest + times.slowestClasses.map { finding(Severity.LOW, "class ${it.name} took ${took(it.millis)}") }
    }

    /** `42.5 s`, `12 s`, `0.01 s`. */
    private fun took(millis: Long) = "${(millis / MILLIS_PER_SECOND).plain()} s"

    private fun finding(severity: Severity, message: String) = Finding(FILES, null, severity, message)

    companion object {
        val ID = CheckId("test-times")
        private const val FILES = "TEST-*.xml"
        private const val NOT_MEASURED = "the test times are not measured"
        private const val COUNT = "count"
        private const val MILLIS_PER_SECOND = 1000.0
    }
}
