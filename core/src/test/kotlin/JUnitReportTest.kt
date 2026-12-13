package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.JUnitSuite
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class JUnitReportTest {
    private val problem = JUnitReport.PROBLEM

    private fun parse(text: String) = JUnitReport.parse(text.toByteArray())

    private fun refused(text: String) = assertFailsWith<CiArtifactsException> { parse(text) }.message

    private fun suite(time: String = "1.000", body: String = "") = """<testsuite name="s" time="$time">$body</testsuite>"""

    private fun case(name: String = "t", time: String = "0.5") = """<testcase name="$name" time="$time"/>"""

    private fun List<JUnitSuite>.shape() =
        map { s -> "${s.name} ${s.millis} " + s.cases.joinToString(",") { "${it.name}=${it.millis}" } }

    /** The time of the one test of a one-class report, in milliseconds. */
    private fun testMillis(time: String) = parse(suite(body = case(time = time))).single().cases.single().millis

    @Test
    fun `a Gradle file gives its class and tests in milliseconds, whatever else it holds`() {
        val suites = parse(
            """<?xml version="1.0" encoding="UTF-8"?>
            |<testsuite name="a.B" tests="3" skipped="1" failures="0" errors="0" timestamp="2026-12-05T10:00:00" time="12.750">
            |  <properties><property name="k" value="v"/></properties>
            |  <testcase name="one" classname="a.B" time="0.010"/>
            |  <testcase name="skipped" classname="a.B" time="0"><skipped/></testcase>
            |  <testcase name="failed" classname="a.B" time="23.606"><failure message="m">trace</failure></testcase>
            |  <system-out><![CDATA[a log: <testcase name="not a test" time="99"/> <testsuite name="x" time="1"/>]]></system-out>
            |  <system-err><![CDATA[]]></system-err>
            |</testsuite>
            """.trimMargin(),
        )
        assertEquals(listOf("a.B 12750 one=10,skipped=0,failed=23606"), suites.shape())
    }

    private fun started(timestamp: String?): Instant? {
        val attribute = timestamp?.let { """ timestamp="$it"""" } ?: ""
        return parse("""<testsuite name="s" time="1"$attribute/>""").single().started
    }

    @Test
    fun `a timestamp with a fraction of a second is the start in UTC, with a Z or without`() {
        assertEquals(Instant.parse("2026-12-13T19:57:31.983Z"), started("2026-12-13T19:57:31.983Z"))
        assertEquals(Instant.parse("2026-12-05T10:00:00.500Z"), started("2026-12-05T10:00:00.5"))
        assertEquals(Instant.parse("2026-12-05T10:00:00.123456789Z"), started("2026-12-05T10:00:00.123456789Z"))
    }

    @Test
    fun `a timestamp to the second only is read but is no start, as it cannot tell classes apart`() {
        assertNull(started("2026-12-05T10:00:00"))
        assertNull(started("2026-12-05T10:00:00Z"))
    }

    @Test
    fun `a suite with no timestamp has no start`() {
        assertNull(started(null))
    }

    @Test
    fun `a timestamp that is not in the pattern is refused`() {
        listOf(
            "", "yesterday", "2026-12-05 10:00:00", "2026-12-05T10:00:00+01:00", "2026-12-05T10:00:00.1234567890Z", "2026-12-05T10:00Z",
            "2026-12-05T10:00:00.Z", "2026-12-05T10:00:00z", "2026-12-05T10:00:00ZZ", "26-12-05T10:00:00", " 2026-12-05T10:00:00",
            "２０２６-12-05T10:00:00", "2026-12-05",
        ).forEach { assertEquals(problem, refused("""<testsuite name="s" time="1" timestamp="$it"/>"""), "timestamp '$it'") }
    }

    @Test
    fun `a timestamp that is not a real date or time is refused`() {
        listOf("2026-13-05T10:00:00Z", "2026-02-30T10:00:00", "2026-12-05T24:00:00", "2026-12-05T10:60:00", "2026-12-00T10:00:00")
            .forEach { assertEquals(problem, refused("""<testsuite name="s" time="1" timestamp="$it"/>"""), "timestamp '$it'") }
    }

    @Test
    fun `a testsuites root gives each of its suites, ignores its other children, and with none is an empty list`() {
        val many = parse(
            """<testsuites name="all" time="3"><properties/>${suite(time = "1")}<extra><x/></extra>
            |<testsuite name="t" time="2"><testcase name="u" time="2"/></testsuite></testsuites>
            """.trimMargin(),
        )
        assertEquals(listOf("s 1000 ", "t 2000 u=2000"), many.shape())
        assertEquals(emptyList(), parse("<testsuites/>").shape())
        assertEquals(emptyList(), parse("""<testsuites><extra/><testsuites time="1"/></testsuites>""").shape())
    }

    @Test
    fun `a time is whole milliseconds, half up`() {
        assertEquals(0, testMillis("0"))
        assertEquals(12_000, testMillis("12"))
        assertEquals(10_000, testMillis("10.000"))
        assertEquals(0, testMillis("0.0004"))
        assertEquals(1, testMillis("0.0005"))
        assertEquals(10_000_000_000L, testMillis("9999999.999999999"))
    }

    @Test
    fun `a time that is not plain decimal seconds is refused, on a test and on a suite`() {
        listOf(
            "-1", "+1", "1e3", "1E3", "1,5", " 1", "1 ", "NaN", "Infinity", "", ".5", "5.", "12345678", "1.1234567890", "٣", "1_0", "0x1",
            "1..2",
        ).forEach {
            assertEquals(problem, refused(suite(body = case(time = it))), "test time '$it'")
            assertEquals(problem, refused(suite(time = it)), "suite time '$it'")
        }
    }

    @Test
    fun `a suite or a test with no time, or no name, is refused, and an empty name is a name`() {
        assertEquals(problem, refused("""<testsuite name="s"/>"""))
        assertEquals(problem, refused("""<testsuite name="s" time="1"><testcase name="t"/></testsuite>"""))
        assertEquals(problem, refused("""<testsuite time="1"/>"""))
        assertEquals(problem, refused("""<testsuite name="s" time="1"><testcase time="1"/></testsuite>"""))
        assertEquals(listOf(" 1000 =500"), parse("""<testsuite name="" time="1"><testcase name="" time="0.5"/></testsuite>""").shape())
    }

    @Test
    fun `a suite or a test where the format has none, and a root that is no report, are refused`() {
        listOf(
            "<testsuite name=\"s\" time=\"1\"><testsuite name=\"i\" time=\"1\"/></testsuite>",
            "<testsuites><testsuite name=\"s\" time=\"1\"><testsuite name=\"i\" time=\"1\"/></testsuite></testsuites>",
            "<testsuites><extra><testsuite name=\"s\" time=\"1\"/></extra></testsuites>",
            "<testsuite name=\"s\" time=\"1\"><properties>${case()}</properties></testsuite>",
            "<testsuites>${case()}</testsuites>",
            "<testsuites><extra>${case()}</extra>${suite()}</testsuites>",
            "<testsuites>${suite()}<extra>${case()}</extra></testsuites>",
            "<testsuites>${suite()}${case()}</testsuites>",
            "<report/>",
            case(),
            "",
            "not xml",
        ).forEach { assertEquals(problem, refused(it), it) }
    }

    @Test
    fun `a DOCTYPE with entities is never expanded, a reference to one is refused, and what is not well-formed is refused`() {
        val bomb = buildString {
            append("""<?xml version="1.0"?><!DOCTYPE testsuite [<!ENTITY lol0 "lol">""")
            for (i in 1..9) append("<!ENTITY lol$i \"" + "&lol${i - 1};".repeat(10) + "\">")
            append("""]><testsuite name="&lol9;" time="1"/>""")
        }
        assertEquals(problem, refused(bomb))
        val entity = """<!ENTITY x SYSTEM "file:///etc/passwd">"""
        val external = """<?xml version="1.0"?><!DOCTYPE testsuite [$entity]><testsuite name="&x;" time="1"/>"""
        assertEquals(problem, refused(external))
        val dtd = """<?xml version="1.0"?><!DOCTYPE testsuite SYSTEM "http://127.0.0.1:9/x.dtd"><testsuite name="s" time="1"/>"""
        assertEquals(listOf("s 1000 "), parse(dtd).shape())
        listOf("<testsuite name=\"s\" time=\"1\">", "<testsuite name=\"s\" time=\"1\"><a></testsuite>", "<testsuite name=s time=1/>")
            .forEach { assertEquals(problem, refused(it), it) }
    }

    @Test
    fun `nesting past 64 levels is refused and 64 is read`() {
        val deep = { depth: Int -> suite(body = "<a>".repeat(depth - 1) + "</a>".repeat(depth - 1)) }
        assertEquals(listOf("s 1000 "), parse(deep(64)).shape())
        assertEquals(problem, refused(deep(65)))
    }

    @Test
    fun `a file over 4 MiB is refused unread with its own text, and one at the bound is read`() {
        val padded = { size: Int ->
            val body = suite()
            (body + " ".repeat(size - body.length)).toByteArray()
        }
        assertEquals(listOf("s 1000 "), JUnitReport.parse(padded(JUnitReport.MAX_BYTES)).shape())
        val message = assertFailsWith<CiArtifactsException> { JUnitReport.parse(padded(JUnitReport.MAX_BYTES + 1)) }.message
        assertEquals(JUnitReport.TOO_LARGE, message)
        assertEquals("a TEST-*.xml in the artifact is over 4 MiB, the most that is read of one", message)
    }

    @Test
    fun `a name of 160 characters is kept, a longer one is cut to 159 and an ellipsis, and a surrogate pair is never split`() {
        val kept = "n".repeat(JUnitReport.MAX_NAME)
        assertEquals(kept, parse(suite(body = case(name = kept))).single().cases.single().name)
        assertEquals("n".repeat(159) + "…", parse(suite(body = case(name = kept + "n"))).single().cases.single().name)
        // The pair's high half is the 159th character: it goes, with its low half, and the cut is 158 characters.
        val straddling = "n".repeat(158) + "😀" + "n".repeat(10)
        assertEquals("n".repeat(158) + "…", parse(suite(body = case(name = straddling))).single().cases.single().name)
        assertEquals("n".repeat(159) + "…", parse("""<testsuite name="${kept}n" time="1"/>""").single().name)
    }

    @Test
    fun `only elements and attributes in no namespace are read`() {
        // A namespaced attribute is no attribute of that name: a test with only `a:time` lacks its time, and the plain one wins.
        val declared = """xmlns:a="urn:a""""
        assertEquals(problem, refused("""<testsuite $declared name="s" time="1"><testcase name="t" a:time="0.5"/></testsuite>"""))
        assertEquals(problem, refused("""<testsuite $declared a:name="s" time="1"/>"""))
        assertEquals(problem, refused("""<testsuite $declared name="s" a:time="1"/>"""))
        assertEquals(
            listOf("s 99000 t=99000"),
            parse(
                """<testsuite $declared name="s" a:time="0.001" time="99">
                |<testcase a:name="x" name="t" a:time="1" time="99"/></testsuite>
                """.trimMargin(),
            ).shape(),
        )
        // A namespaced element is an unknown one: as the root it is refused, deeper it is ignored like any other.
        assertEquals(problem, refused("""<a:testsuite xmlns:a="urn:a" name="s" time="1"/>"""))
        assertEquals(problem, refused("""<testsuite xmlns="urn:a" name="s" time="1"/>"""))
        assertEquals(problem, refused("""<a:testsuites xmlns:a="urn:a"/>"""))
        assertEquals(
            listOf("s 1000 t=500"),
            parse(
                """<testsuite $declared name="s" time="1"><a:testcase name="n" time="x"/><testcase name="t" time="0.5"/></testsuite>""",
            ).shape(),
        )
        assertEquals(
            listOf("s 1000 "),
            parse("""<testsuites $declared><a:testsuite name="n" time="9"/><testsuite name="s" time="1"/></testsuites>""").shape(),
        )
        // An element that undoes the default namespace is in none.
        assertEquals(listOf("s 1000 "), parse("""<testsuite xmlns="" name="s" time="1"/>""").shape())
    }

    @Test
    fun `a name is plain text, whatever the file holds, where it is cut or not`() {
        // XML 1.0 forbids the C0 controls, but allows DEL, the C1 ones and the format characters.
        val odd = "a\u202Eb\u200Bc\u0085d\u007Fe"
        assertEquals("a b c d e", parse(suite(body = case(name = odd))).single().cases.single().name)
        assertEquals("a b c d e", parse("""<testsuite name="$odd" time="1"/>""").single().name)
        val long = "x".repeat(JUnitReport.MAX_NAME + 10) + "\u200B"
        assertEquals("x".repeat(159) + "…", parse(suite(body = case(name = long))).single().cases.single().name)
        assertEquals("x ".repeat(79) + "x…", parse(suite(body = case(name = "x\u200B".repeat(100)))).single().cases.single().name)
    }
}
