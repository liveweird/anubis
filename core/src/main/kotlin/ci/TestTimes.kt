package ch.nokillswit.anubis.ci

/** A [name] and how long it took, in whole milliseconds. */
class Timed(val name: String, val millis: Long)

/**
 * How long a repo's tests took, summed over every `TEST-*.xml` of an artifact whatever its directory (Gradle writes one per class,
 * and a repo may have several test tasks): [tests] of them in all, [over] of which took more than [SLOW_MILLIS] (strictly: 10.000 s
 * is not over), the sum of the classes' times [classMillis] (not wall-clock time: forks run side by side), and the
 * [TOP_TESTS] slowest tests and [TOP_CLASSES] slowest classes, slowest first.
 *
 * The first test of each test JVM carries the JVM's cold start (a database container, migrations, the app's boot), so it is held to
 * no bar: [tests] counts it, but [over] and [slowestTests] never do, and the [TOP_TESTS] slowest of them are [firstInJvm] (see
 * [JvmStarts] for how one is told). With at least one test, [slowestClasses] is not empty; [slowestTests] is empty only when every
 * test is a JVM's first.
 */
class TestTimes(
    val tests: Int,
    val over: Int,
    val classMillis: Long,
    val slowestTests: List<Timed>,
    val slowestClasses: List<Timed>,
    val firstInJvm: List<Timed>,
) {
    companion object {
        /** The ceiling of a test's own time, in seconds: the `10` of `tests_over_10s`. */
        const val SLOW_SECONDS = 10L
        const val SLOW_MILLIS = SLOW_SECONDS * 1_000
        const val TOP_TESTS = 10
        const val TOP_CLASSES = 5

        /** The most tests an artifact may hold: past it the artifact is an `ERROR` (a bound on what a CI can make a run hold). */
        const val MAX_TESTS = 200_000
    }
}

/**
 * The [TestTimes] of the `TEST-*.xml` files handed to [add] one at a time with their directory, none of them kept (see
 * [ArtifactZip.read]). The first file [JUnitReport] refuses, or the bound of [TestTimes.MAX_TESTS], is the failure: no further file
 * is read, and [result] throws it, every time it is asked. [add] never throws (the reader's every exception is a
 * [CiArtifactsException], which it keeps), so it is safe as the callback of the zip reader; [wants] says whether a next file is
 * worth inflating whole.
 *
 * Which test is a JVM's first is known only when every file has been seen (the zip is in no time order), so each class's first test
 * is held aside, with the class's start, time and directory, until [result] applies [JvmStarts]; every other test is counted as it
 * comes. The held are at most [MAX_RUNS] (the zip's own bound of entries): past it a class is counted whole at once and the rule is
 * not applied at all, which is the strict side, so memory stays bounded however many classes a file holds.
 */
internal class TestTimesTally {
    private var tests = 0
    private var over = 0
    private var classMillis = 0L
    private val slowestTests = Slowest(TestTimes.TOP_TESTS)
    private val slowestClasses = Slowest(TestTimes.TOP_CLASSES)
    private val runs = mutableListOf<SuiteRun>()
    private var overflow = false
    private var failure: CiArtifactsException? = null

    /** Whether the next file is worth reading: no failure has been kept yet. */
    fun wants(): Boolean = failure == null

    /** Counts the tests of one file [xml] of [directory]; a file that is not valid is kept as the failure, and no next file is read. */
    fun add(directory: String, xml: ByteArray) {
        if (failure != null) return
        try {
            JUnitReport.parse(xml).forEach { count(directory, it) }
        } catch (e: CiArtifactsException) {
            failure = e
        }
    }

    /** What was counted; the first failure when there was one. Asking again gives the same answer. */
    fun result(): TestTimes {
        failure?.let { throw it }
        val opened = if (overflow) emptySet() else JvmStarts.opened(runs)
        val ordinary = slowestTests.copy()
        val firstInJvm = Slowest(TestTimes.TOP_TESTS)
        var slow = over
        runs.forEachIndexed { index, run ->
            val first = run.first ?: return@forEachIndexed
            val name = "${run.name} > ${first.name}"
            if (index in opened) {
                firstInJvm.offer(first.millis) { name }
            } else {
                if (first.millis > TestTimes.SLOW_MILLIS) slow++
                ordinary.offer(first.millis) { name }
            }
        }
        return TestTimes(tests, slow, classMillis, ordinary.items.toList(), slowestClasses.items.toList(), firstInJvm.items.toList())
    }

    private fun count(directory: String, suite: JUnitSuite) {
        classMillis += suite.millis
        slowestClasses.offer(suite.millis) { suite.name }
        val hold = runs.size < MAX_RUNS
        if (!hold) overflow = true
        suite.cases.forEachIndexed { index, case ->
            if (++tests > TestTimes.MAX_TESTS) throw CiArtifactsException(TOO_MANY)
            if (index > 0 || !hold) ordinary(suite, case)
        }
        if (hold) runs += SuiteRun(directory, suite.name, suite.started, suite.millis, suite.cases.firstOrNull())
    }

    private fun ordinary(suite: JUnitSuite, case: JUnitCase) {
        if (case.millis > TestTimes.SLOW_MILLIS) over++
        slowestTests.offer(case.millis) { "${suite.name} > ${case.name}" }
    }

    /** The slowest items offered, at most [capacity]: time descending, then name ascending. */
    private class Slowest(private val capacity: Int) {
        val items = mutableListOf<Timed>()

        /** A list of its own with the same items. */
        fun copy(): Slowest = Slowest(capacity).also { it.items += items }

        /**
         * Takes the item unless the list is full and it is faster than the last. [name] is built for every item that is not faster
         * than the last of a full list, so also for one that ties with it and then sorts out behind it (by name) and is dropped.
         */
        fun offer(millis: Long, name: () -> String) {
            if (items.size == capacity && millis < items.last().millis) return
            val timed = Timed(name(), millis)
            val at = items.indexOfFirst { before(timed, it) }
            items.add(if (at < 0) items.size else at, timed)
            if (items.size > capacity) items.removeAt(items.lastIndex)
        }

        private fun before(one: Timed, other: Timed): Boolean =
            one.millis > other.millis || (one.millis == other.millis && one.name < other.name)
    }

    private companion object {
        const val MAX_RUNS = ArtifactZip.MAX_ENTRIES
        const val TOO_MANY = "the TEST-*.xml files in the artifact hold more than ${TestTimes.MAX_TESTS} tests"
    }
}
