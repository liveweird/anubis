package ch.nokillswit.anubis.checks

import ch.nokillswit.anubis.ci.TestTimes
import ch.nokillswit.anubis.model.Direction
import ch.nokillswit.anubis.model.Finding
import ch.nokillswit.anubis.model.Measurement
import ch.nokillswit.anubis.model.Severity
import ch.nokillswit.anubis.model.plain

/**
 * What [CiTestTimes] says of the runs it measured: the median of each number over the [TestTimes] of the runs, and the findings of
 * one run's [TestTimes].
 */
internal object TestTimesRuns {
    const val FILES = "TEST-*.xml"
    private const val COUNT = "count"
    private const val MILLIS_PER_SECOND = 1000.0

    /**
     * The middle of [this] sorted. With an even number, the strict side by [higherIsBetter]: the lower of the two middle ones for
     * a number that is better when higher, the higher one for a number that is better when lower.
     */
    private fun <T : Comparable<T>> List<T>.middle(higherIsBetter: Boolean = false): T =
        sorted()[if (higherIsBetter) (size - 1) / 2 else size / 2]

    /**
     * The measurements of [runs] (each with a test): the middle value of each; with an even number of runs the strict side, the
     * higher of the two middle ones for a number better when lower, the lower for `test_count` (better when higher);
     * `jvm_first_test_s` is the middle over the runs that have a first test of a JVM, and is
     * left out when none does. A run with no test left for the bars has the slowest test 0.
     */
    fun measurements(runs: List<TestTimes>): List<Measurement> {
        val firsts = runs.mapNotNull { it.firstInJvm.firstOrNull()?.millis }
        return listOfNotNull(
            seconds("slowest_test_s", runs.map { it.slowestTests.firstOrNull()?.millis ?: 0L }.middle()),
            Measurement("tests_over_10s", runs.map { it.over }.middle().toDouble(), COUNT, Direction.LOWER_IS_BETTER),
            seconds("slowest_class_s", runs.map { it.slowestClasses.first().millis }.middle()),
            count(runs.map { it.tests }.middle(higherIsBetter = true)),
            seconds("classes_total_s", runs.map { it.classMillis }.middle()),
            if (firsts.isEmpty()) null else seconds("jvm_first_test_s", firsts.middle()),
        )
    }

    private fun seconds(name: String, millis: Long) = Measurement(name, millis / MILLIS_PER_SECOND, "s", Direction.LOWER_IS_BETTER)

    fun count(tests: Int) = Measurement("test_count", tests.toDouble(), COUNT, Direction.HIGHER_IS_BETTER)

    fun findings(times: TestTimes): List<Finding> {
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
        val first = times.firstInJvm.map {
            val took = "test ${it.name} took ${took(it.millis)}"
            finding(Severity.LOW, "$took, the first test of its JVM: it carries the JVM's start and is held to no bar")
        }
        return tests + rest + first + times.slowestClasses.map { finding(Severity.LOW, "class ${it.name} took ${took(it.millis)}") }
    }

    /** `42.5 s`, `12 s`, `0.01 s`. */
    private fun took(millis: Long) = "${(millis / MILLIS_PER_SECOND).plain()} s"

    fun finding(severity: Severity, message: String) = Finding(FILES, null, severity, message)
}
