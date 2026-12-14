package ch.nokillswit.anubis.ci

import java.time.Instant

/**
 * One test class as the fork rule of [JvmStarts] sees it: the [directory] of its `TEST-*.xml` in the artifact (one test task), its
 * [name], when it [started] (null: the file states none, or only to the second), the [millis] it took and its [first] test in file
 * order (null: the class has no test).
 */
internal class SuiteRun(val directory: String, val name: String, val started: Instant?, val millis: Long, val first: JUnitCase?)

/**
 * Which test classes opened a test JVM. Gradle names no fork in its `TEST-*.xml`, but it runs one class at a time in a fork and
 * hands a class to a free fork, so within ONE directory (one test task, which forks its own JVMs) the start times and durations say
 * how many forks ran: sort the classes by start (a tie keeps the order given), keep each fork's end (start + time); a class that
 * starts before EVERY fork so far has ended found none free, so it opened a new JVM; any other takes a fork that has ended (the end is
 * inclusive: a class that starts the moment a fork ends reuses it), the earliest-ending one, which one does not matter. Every class
 * is a part of the rule, one with no test too (it holds a fork).
 *
 * The rule errs only towards strictness: a fork it misses (`forkEvery`, a late hand-over) simply stays under the bars. A directory
 * where one class has no start with a fraction of a second is not judged at all: nothing in it opened a JVM.
 */
internal object JvmStarts {
    /** The indexes into [runs] of the classes that opened a JVM. */
    fun opened(runs: List<SuiteRun>): Set<Int> {
        val opened = mutableSetOf<Int>()
        runs.indices.groupBy { runs[it].directory }.values.forEach { opened += openedIn(runs, it) }
        return opened
    }

    private fun openedIn(runs: List<SuiteRun>, indexes: List<Int>): List<Int> {
        val opened = mutableListOf<Int>()
        val ends = mutableListOf<Instant>()
        val starts = indexes.map { (runs[it].started ?: return emptyList()) to it }
        starts.sortedBy { it.first }.forEach { (start, index) ->
            val end = start.plusMillis(runs[index].millis)
            val free = ends.indices.filter { !ends[it].isAfter(start) }.minByOrNull { ends[it] }
            if (free == null) {
                opened += index
                ends += end
            } else {
                ends[free] = end
            }
        }
        return opened
    }
}
