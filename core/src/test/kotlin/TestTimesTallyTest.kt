package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.TestTimes
import ch.nokillswit.anubis.ci.TestTimesTally
import ch.nokillswit.anubis.ci.Timed
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TestTimesTallyTest {
    /** A file of class [name] whose tests are [tests], each a name to its time in seconds. */
    private fun file(name: String, time: String, vararg tests: Pair<String, String>): ByteArray {
        val cases = tests.joinToString("") { """<testcase name="${it.first}" time="${it.second}"/>""" }
        return """<testsuite name="$name" time="$time">$cases</testsuite>""".toByteArray()
    }

    private fun tally(vararg files: ByteArray) = TestTimesTally().also { tally -> files.forEach { tally.add("", it) } }

    private val base = Instant.parse("2026-12-13T19:57:00Z")
    private val withFraction = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)
    private val toTheSecond = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss").withZone(ZoneOffset.UTC)

    /** A file of class [name] that started [start] seconds after [base] (none: no timestamp) and took [time] seconds. */
    private fun stamped(
        start: Double?,
        name: String,
        time: Double,
        vararg tests: Pair<String, String>,
        format: DateTimeFormatter = withFraction,
    ): ByteArray {
        val cases = tests.joinToString("") { """<testcase name="${it.first}" time="${it.second}"/>""" }
        val timestamp = start?.let { """ timestamp="${format.format(base.plusMillis(Math.round(it * 1000)))}"""" } ?: ""
        return """<testsuite name="$name"$timestamp time="$time">$cases</testsuite>""".toByteArray()
    }

    /** The tally of files, each with the directory of its test task. */
    private fun tallyIn(vararg files: Pair<String, ByteArray>) =
        TestTimesTally().also { tally -> files.forEach { tally.add(it.first, it.second) } }

    private fun List<Timed>.shape() = map { "${it.name}=${it.millis}" }

    @Test
    fun `two files sum, a test of exactly 10 s is not over and one a millisecond more is`() {
        val times = tally(
            file("a.A", "10.001", "x" to "10.000", "y" to "10.001"),
            file("b.B", "2.5", "z" to "0.5"),
        ).result()
        assertEquals(3, times.tests)
        assertEquals(1, times.over)
        assertEquals(12_501, times.classMillis)
        assertEquals(10_000L, TestTimes.SLOW_MILLIS)
    }

    @Test
    fun `the slowest are ordered by time then name, and a test is named by its class and its own name`() {
        val times = tally(
            file("a.A", "3", "b" to "1", "a" to "1", "c" to "2"),
            file("b.B", "1", "a" to "1"),
        ).result()
        assertEquals(listOf("a.A > c=2000", "a.A > a=1000", "a.A > b=1000", "b.B > a=1000"), times.slowestTests.shape())
        assertEquals(listOf("a.A=3000", "b.B=1000"), times.slowestClasses.shape())
    }

    @Test
    fun `the lists hold ten tests and five classes, a later slower one enters, a later faster one is dropped`() {
        val tests = (1..12).map { "t$it" to "$it" }.toTypedArray()
        val times = tally(file("a.A", "78", *tests)).result()
        assertEquals((12 downTo 3).map { "a.A > t$it=${it * 1000}" }, times.slowestTests.shape())
        val classes = (1..7).map { file("c$it", "$it", "t" to "1") }
        assertEquals((7 downTo 3).map { "c$it=${it * 1000}" }, tally(*classes.toTypedArray()).result().slowestClasses.shape())
        // Nine tests, then a slower one that fills the list, one that ties the last (and sorts after it), and a faster one.
        val nine = (1..9).map { "t$it" to "$it" }.toTypedArray()
        val later = tally(
            file("a.A", "45", *nine),
            file("b.B", "11.5", "slow" to "10", "tie" to "1", "fast" to "0.5"),
        ).result()
        assertEquals(listOf("b.B > slow=10000") + (9 downTo 1).map { "a.A > t$it=${it * 1000}" }, later.slowestTests.shape())
    }

    @Test
    fun `after a refused file no other is counted, and the result throws the first failure every time`() {
        val bad = "<report/>".toByteArray()
        val worse = "not xml".toByteArray()
        val tally = tally(file("a.A", "1", "x" to "1"), bad, file("b.B", "1", "y" to "1"), worse)
        val first = assertFailsWith<CiArtifactsException> { tally.result() }
        val second = assertFailsWith<CiArtifactsException> { tally.result() }
        assertSame(first, second)
        assertEquals(JUnitReport.PROBLEM, first.message)
        assertNull(first.cause)
    }

    @Test
    fun `the tally wants the next file until a file has failed`() {
        val tally = TestTimesTally()
        assertTrue(tally.wants())
        tally.add("", file("a.A", "1", "x" to "1"))
        assertTrue(tally.wants())
        tally.add("", "not xml".toByteArray())
        assertFalse(tally.wants())
    }

    @Test
    fun `exactly 200000 tests are counted and one more is the bound's failure`() {
        val cases = """<testcase name="t" time="0"/>""".repeat(100_000)
        val hundredThousand = """<testsuite name="s" time="0">$cases</testsuite>""".toByteArray()
        val full = tally(hundredThousand, hundredThousand)
        assertEquals(TestTimes.MAX_TESTS, full.result().tests)
        full.add("", file("a.A", "1", "x" to "1"))
        val failure = assertFailsWith<CiArtifactsException> { full.result() }
        assertEquals("the TEST-*.xml files in the artifact hold more than 200000 tests", failure.message)
        // A file after the failure is not read, and the failure stands.
        full.add("", file("b.B", "1", "y" to "1"))
        assertSame(failure, assertFailsWith<CiArtifactsException> { full.result() })
    }

    @Test
    fun `files with no timestamp take no test out and leave no first test of a JVM`() {
        val times = tally(file("a.A", "3", "b" to "1", "a" to "2")).result()
        assertEquals(emptyList(), times.firstInJvm)
        assertEquals(listOf("a.A > a=2000", "a.A > b=1000"), times.slowestTests.shape())
    }

    @Test
    fun `three forks that run side by side give three first tests of a JVM, and the rest of each class is counted`() {
        val times = tallyIn(
            "test" to stamped(0.0, "a.A", 0.6, "a1" to "0.3", "a2" to "0.2"),
            "test" to stamped(0.2, "b.B", 20.6, "b1" to "20.5", "b2" to "0.1"),
            "test" to stamped(0.3, "c.C", 24.5, "c1" to "24.4", "c2" to "0.1"),
            // The first fork to end (A's, at 0.6) takes this one, B's is taken by the next.
            "test" to stamped(20.9, "d.D", 2.3, "d1" to "2.2", "d2" to "11"),
            "test" to stamped(25.0, "e.E", 1.0, "e1" to "1"),
        ).result()
        assertEquals(listOf("c.C > c1=24400", "b.B > b1=20500", "a.A > a1=300"), times.firstInJvm.shape())
        val slowest = listOf("d.D > d2=11000", "d.D > d1=2200", "e.E > e1=1000", "a.A > a2=200", "b.B > b2=100", "c.C > c2=100")
        assertEquals(slowest, times.slowestTests.shape())
        assertEquals(9, times.tests)
        assertEquals(1, times.over)
        assertEquals(listOf("c.C=24500", "b.B=20600", "d.D=2300", "e.E=1000", "a.A=600"), times.slowestClasses.shape())
    }

    @Test
    fun `Toadie's first classes, the second starting 15 ms after the first ended, are two forks and not three`() {
        // Toadie's artifact of run 49156187710 (2026-12-13): AnnotationKeyTest starts after AggregationQueryTest has ended.
        val times = tallyIn(
            "test" to stamped(0.0, "ch.AggregationQueryTest", 0.594, "numeric" to "0.247"),
            "test" to stamped(0.223, "ch.AnnotationKeyConcurrencyTest", 20.581, "concurrent" to "20.560"),
            "test" to stamped(0.609, "ch.AnnotationKeyTest", 24.486, "keys" to "24.400"),
        ).result()
        val firsts = listOf("ch.AnnotationKeyConcurrencyTest > concurrent=20560", "ch.AggregationQueryTest > numeric=247")
        assertEquals(firsts, times.firstInJvm.shape())
        assertEquals(listOf("ch.AnnotationKeyTest > keys=24400"), times.slowestTests.shape())
        assertEquals(1, times.over)
    }

    @Test
    fun `one fork that runs the classes one after the other takes out only the first test of the first class`() {
        val times = tallyIn(
            "test" to stamped(3.0, "c.C", 1.0, "c1" to "30"),
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1", "a2" to "2"),
            "test" to stamped(1.5, "b.B", 1.0, "b1" to "20", "b2" to "3"),
        ).result()
        assertEquals(listOf("a.A > a1=1000"), times.firstInJvm.shape())
        assertEquals(listOf("c.C > c1=30000", "b.B > b1=20000", "b.B > b2=3000", "a.A > a2=2000"), times.slowestTests.shape())
        assertEquals(5, times.tests)
        assertEquals(2, times.over)
    }

    @Test
    fun `two directories are judged apart, each task has its own JVMs`() {
        val times = tallyIn(
            "r/test" to stamped(0.0, "a.A", 1.0, "a1" to "1", "a2" to "2"),
            // Started after the other directory's class has ended: with one fork for both it would reuse it.
            "r/planTest" to stamped(5.0, "p.P", 1.0, "p1" to "4", "p2" to "3"),
            "r/planTest" to stamped(7.0, "q.Q", 1.0, "q1" to "5"),
            "r/test" to stamped(0.5, "b.B", 1.0, "b1" to "6"),
        ).result()
        assertEquals(listOf("b.B > b1=6000", "p.P > p1=4000", "a.A > a1=1000"), times.firstInJvm.shape())
        assertEquals(listOf("q.Q > q1=5000", "p.P > p2=3000", "a.A > a2=2000"), times.slowestTests.shape())
        assertEquals(6, times.tests)
    }

    @Test
    fun `a directory where one class has no timestamp is not judged, and another directory still is`() {
        val times = tallyIn(
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1"),
            "test" to stamped(null, "b.B", 1.0, "b1" to "2"),
            "planTest" to stamped(0.0, "p.P", 1.0, "p1" to "3"),
        ).result()
        assertEquals(listOf("p.P > p1=3000"), times.firstInJvm.shape())
        assertEquals(listOf("b.B > b1=2000", "a.A > a1=1000"), times.slowestTests.shape())
    }

    @Test
    fun `a directory where a class is stamped to the second only is not judged, even next to a precise one`() {
        // Both start in the same second, so to the second they look like two JVMs; nothing is taken out.
        val sameSecond = tallyIn(
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1", format = toTheSecond),
            "test" to stamped(0.4, "b.B", 1.0, "b1" to "2", format = toTheSecond),
        ).result()
        assertEquals(emptyList(), sameSecond.firstInJvm.shape())
        assertEquals(listOf("b.B > b1=2000", "a.A > a1=1000"), sameSecond.slowestTests.shape())
        val mixed = tallyIn(
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1"),
            "test" to stamped(0.4, "b.B", 1.0, "b1" to "2", format = toTheSecond),
        ).result()
        assertEquals(emptyList(), mixed.firstInJvm.shape())
        assertEquals(2, mixed.slowestTests.size)
    }

    @Test
    fun `a class that starts exactly when a fork ended reuses it, one a millisecond sooner opens another`() {
        val reused = tallyIn(
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1"),
            "test" to stamped(1.0, "b.B", 1.0, "b1" to "2"),
        ).result()
        assertEquals(listOf("a.A > a1=1000"), reused.firstInJvm.shape())
        assertEquals(listOf("b.B > b1=2000"), reused.slowestTests.shape())
        val opened = tallyIn(
            "test" to stamped(0.0, "a.A", 1.0, "a1" to "1"),
            "test" to stamped(0.999, "b.B", 1.0, "b1" to "2"),
        ).result()
        assertEquals(listOf("b.B > b1=2000", "a.A > a1=1000"), opened.firstInJvm.shape())
        assertEquals(emptyList(), opened.slowestTests.shape())
    }

    @Test
    fun `a class with no test still holds its fork while it runs`() {
        val times = tallyIn(
            "test" to stamped(0.0, "x.X", 1.0),
            "test" to stamped(0.5, "p.P", 4.5, "p1" to "3"),
            // The empty class's fork is free at 1.0: this one runs on it, so it opens no JVM.
            "test" to stamped(3.0, "q.Q", 1.0, "q1" to "2"),
        ).result()
        assertEquals(listOf("p.P > p1=3000"), times.firstInJvm.shape())
        assertEquals(listOf("q.Q > q1=2000"), times.slowestTests.shape())
    }

    @Test
    fun `when every test is the first of a JVM the slowest test list is empty and the tests are counted`() {
        val times = tallyIn("test" to stamped(0.0, "a.A", 12.0, "a1" to "11.5")).result()
        assertEquals(1, times.tests)
        assertEquals(0, times.over)
        assertEquals(emptyList(), times.slowestTests.shape())
        assertEquals(listOf("a.A > a1=11500"), times.firstInJvm.shape())
        assertEquals(listOf("a.A=12000"), times.slowestClasses.shape())
    }

    @Test
    fun `the first tests of a JVM are the ten slowest, slowest first, and asking twice gives the same`() {
        val classes = (1..12).map { "test" to stamped(0.0, "c$it", 100.0, "t" to "$it") }
        val tally = tallyIn(*classes.toTypedArray())
        val times = tally.result()
        assertEquals((12 downTo 3).map { "c$it > t=${it * 1000}" }, times.firstInJvm.shape())
        assertEquals(12, times.tests)
        assertEquals(times.firstInJvm.shape(), tally.result().firstInJvm.shape())
        assertEquals(times.slowestTests.shape(), tally.result().slowestTests.shape())
    }

    @Test
    fun `past 5000 classes the first tests are counted as any test, the strict side, and 5000 are still judged`() {
        val suites = { count: Int ->
            val body = (0 until count).joinToString("") {
                val at = withFraction.format(base.plusSeconds(it * 2L))
                """<testsuite name="s$it" timestamp="$at" time="1"><testcase name="t" time="0.5"/></testsuite>"""
            }
            "<testsuites>$body</testsuites>".toByteArray()
        }
        val judged = tallyIn("test" to suites(5000)).result()
        assertEquals(listOf("s0 > t=500"), judged.firstInJvm.shape())
        assertEquals(5000, judged.tests)
        val overflown = tallyIn("test" to suites(5001)).result()
        assertEquals(emptyList(), overflown.firstInJvm.shape())
        assertEquals(5001, overflown.tests)
        assertEquals(10, overflown.slowestTests.size)
    }
}
