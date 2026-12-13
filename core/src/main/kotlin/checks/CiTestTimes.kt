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
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Severity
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
 * `classes_total_s` (the sum of the classes' times, not wall-clock time), `jvm_first_test_s` and `artifact_age_days`.
 *
 * Two things make a run's numbers unfair, and both are met. A test JVM's cold start (a database container, migrations, the app's
 * boot: 12 to 20 s on a CI runner) is charged to the first test that runs in it, so the first test of each JVM
 * ([TestTimes.firstInJvm], told by `JvmStarts` from the classes' starts, each with a fraction of a second) is held to no bar: it is
 * left out of `slowest_test_s` and `tests_over_10s` and shown as `jvm_first_test_s`, the slowest of them (left out when the run
 * has none, and no pack puts a bar on it). And one commit varies a lot between runners, so each number is the MEDIAN over the
 * runs measured: the newest (at most [CiReports.MAX_DOWNLOADS]) artifacts that hold `TEST-*.xml` with at least one test, all read
 * (a docs-only run uploads none: it is passed over). With an odd number of runs the middle value, with an even one the strict side
 * of the two middle ones (the higher for a number better when lower, the lower for `test_count`); `jvm_first_test_s` is the median
 * over the runs that have one. `artifact_age_days` is the age of the NEWEST run measured.
 *
 * Findings: a "measured from" line for each run measured, the one that says the times are the median of those runs, then the NEWEST
 * run's own: the [TestTimes.TOP_TESTS] slowest tests (`MEDIUM` when over the ceiling, and how many more are over it), a `LOW` one for
 * each of its JVM-first tests, and the [TestTimes.TOP_CLASSES] slowest classes.
 *
 * When no artifact holds a `TEST-*.xml`, or the files hold no test, the times are NOT MEASURED: left out, never 0, and a finding says
 * so (a pack with a bar on them is an `ERROR`, never a pass). A repo with no artifact at all, a zip over its bounds, a `TEST-*.xml`
 * that is not valid (or over 4 MiB), or more than 200,000 tests is an `ERROR`, never a silent pass; unless the failure is of an
 * artifact after the first and something was looked at: that ends the look there, what was read is used, and a finding says why it
 * stopped.
 */
class CiTestTimes(private val reports: CiReports, private val clock: Clock) : Check {
    override val id = ID
    override val kind = CheckKind.TOOL
    override val measures = setOf(
        "slowest_test_s", "tests_over_10s", "slowest_class_s", "test_count", "classes_total_s", "jvm_first_test_s", "artifact_age_days",
    )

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

    /** The artifacts looked at, newest first, the ones whose files hold times (when there are any) and why the look stopped. */
    private class Looked(
        val runs: MutableList<CiRun> = mutableListOf(),
        val found: MutableList<Found> = mutableListOf(),
        var stopped: String? = null,
    )

    private class Found(val run: CiRun, val times: TestTimes)

    private fun look(address: String): Looked {
        val looked = Looked()
        try {
            for (artifact in reports.recent(address)) {
                val times = artifact.testTimes()
                looked.runs += artifact.run
                if (times != null) looked.found += Found(artifact.run, times)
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
        val cut = looked.stopped?.let(ReportsArtifact::stopped)
        val measured = looked.found.filter { it.times.tests > 0 }
        return when {
            looked.found.isEmpty() -> {
                val run = looked.runs.first()
                val age = ReportsArtifact.ageDays(run, clock)
                val none = "${ReportsArtifact.holdsNo(looked.runs, FILES)}: $NOT_MEASURED"
                outcome(listOf(ReportsArtifact.age(age)), listOfNotNull(told(run, age), finding(Severity.LOW, none), cut))
            }
            measured.isEmpty() -> {
                val run = looked.found.first().run
                val age = ReportsArtifact.ageDays(run, clock)
                val none = "the $FILES files of run ${run.id} hold no test: $NOT_MEASURED"
                val measurements = listOf(TestTimesRuns.count(0), ReportsArtifact.age(age))
                outcome(measurements, listOfNotNull(told(run, age), finding(Severity.LOW, none), cut))
            }
            else -> median(measured, cut)
        }
    }

    private fun told(run: CiRun, age: Double) = ReportsArtifact.measuredFrom(run, age, "")

    /** The measurements and findings of the [measured] runs (newest first, each with a test): the median of each number. */
    private fun median(measured: List<Found>, cut: Finding?): CheckOutcome {
        val newest = measured.first()
        val ids = measured.joinToString { it.run.id.toString() }
        val said = finding(Severity.LOW, "the times are the median of ${measured.size} run(s): $ids")
        val from = measured.map { told(it.run, ReportsArtifact.ageDays(it.run, clock)) }
        return outcome(
            TestTimesRuns.measurements(measured.map { it.times }) + ReportsArtifact.age(ReportsArtifact.ageDays(newest.run, clock)),
            from + said + TestTimesRuns.findings(newest.times) + listOfNotNull(cut),
        )
    }

    private fun outcome(measurements: List<Measurement>, findings: List<Finding>) = CheckOutcome(measurements, findings, provenance)

    private fun finding(severity: Severity, message: String) = TestTimesRuns.finding(severity, message)

    companion object {
        val ID = CheckId("test-times")
        private const val FILES = TestTimesRuns.FILES
        private const val NOT_MEASURED = "the test times are not measured"
    }
}
