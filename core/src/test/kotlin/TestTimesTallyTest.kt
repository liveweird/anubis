package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.TestTimes
import ch.nokillswit.anubis.ci.TestTimesTally
import ch.nokillswit.anubis.ci.Timed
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

    private fun tally(vararg files: ByteArray) = TestTimesTally().also { files.forEach(it::add) }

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
        tally.add(file("a.A", "1", "x" to "1"))
        assertTrue(tally.wants())
        tally.add("not xml".toByteArray())
        assertFalse(tally.wants())
    }

    @Test
    fun `exactly 200000 tests are counted and one more is the bound's failure`() {
        val cases = """<testcase name="t" time="0"/>""".repeat(100_000)
        val hundredThousand = """<testsuite name="s" time="0">$cases</testsuite>""".toByteArray()
        val full = tally(hundredThousand, hundredThousand)
        assertEquals(TestTimes.MAX_TESTS, full.result().tests)
        full.add(file("a.A", "1", "x" to "1"))
        val failure = assertFailsWith<CiArtifactsException> { full.result() }
        assertEquals("the TEST-*.xml files in the artifact hold more than 200000 tests", failure.message)
        // A file after the failure is not read, and the failure stands.
        full.add(file("b.B", "1", "y" to "1"))
        assertSame(failure, assertFailsWith<CiArtifactsException> { full.result() })
    }
}
