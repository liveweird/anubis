package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.JUnitReport
import ch.nokillswit.anubis.ci.KoverReport
import ch.nokillswit.anubis.ci.refusingUnexpected
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.PrintStream
import java.util.MissingResourceException
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

/** What both XML readers owe the one factory they share: what the JDK's parser throws, what it is given, and what is kept. */
class UntrustedXmlTest {
    private val junit = JUnitReport.PROBLEM
    private val kover = "the Kover report in the artifact is not a valid JaCoCo-format report"
    private val validSuite = """<testsuite name="s" time="1"><testcase name="t" time="0.5"/></testsuite>"""
    private val validReport = """<report><counter type="LINE" missed="1" covered="2"/></report>"""

    /** A reader's refusal of [bytes]: its message, and that it has no cause. */
    private fun junitRefusal(bytes: ByteArray): String? = refusal { JUnitReport.parse(bytes) }

    private fun koverRefusal(bytes: ByteArray): String? = refusal { KoverReport.parse(bytes) }

    private fun refusal(read: () -> Any): String? {
        val refused = assertFailsWith<CiArtifactsException> { read() }
        assertNull(refused.cause, "a refusal never keeps the parser's exception")
        return refused.message
    }

    /** What [action] wrote to the process's error stream (the JDK's parser prints `[Fatal Error]` there). */
    private fun errorOutput(action: () -> Unit): String {
        val original = System.err
        val captured = ByteArrayOutputStream()
        System.setErr(PrintStream(captured, true, Charsets.UTF_8))
        try {
            action()
        } finally {
            System.setErr(original)
        }
        return captured.toString(Charsets.UTF_8)
    }

    @Test
    fun `a refused part has no cause, whatever the parser said`() {
        listOf("not xml", "<testsuite name=\"s\" time=\"1\">", "<testsuite name=s/>", "").forEach {
            assertEquals(junit, junitRefusal(it.toByteArray()), it)
        }
        listOf("not xml", "<report>", "<report><a></report>", "").forEach { assertEquals(kover, koverRefusal(it.toByteArray()), it) }
        assertEquals(JUnitReport.TOO_LARGE, junitRefusal(ByteArray(JUnitReport.MAX_BYTES + 1)))
    }

    @Test
    fun `a DOCTYPE whose subset holds a control character is the constant refusal, not the JDK's MissingResourceException`() {
        // The audit's 54 bytes: the JDK throws java.util.MissingResourceException (InvalidCharInDTD) for them, no XMLStreamException.
        val file = "<!DOCTYPE testsuite [\u0001]><testsuite name=\"s\" time=\"1\"/>".toByteArray()
        assertEquals(54, file.size)
        assertEquals(junit, junitRefusal(file))
        assertEquals(kover, koverRefusal("<!DOCTYPE report [\u0001]>$validReport".toByteArray()))
    }

    private fun refusedAs(thrown: Throwable) = assertFailsWith<CiArtifactsException> { refusingUnexpected("constant") { throw thrown } }

    @Test
    fun `every exception that is not the CI's becomes the given refusal without a cause`() {
        listOf(MissingResourceException("m", "c", "k"), IllegalStateException("s"), IOException("io"), ArithmeticException("a")).forEach {
            val refused = refusedAs(it)
            assertEquals("constant", refused.message)
            assertNull(refused.cause)
        }
        assertEquals(7, refusingUnexpected("constant") { 7 })
        val ours = CiArtifactsException("ours", IOException("kept, it is ours"))
        assertSame(ours, refusedAs(ours))
    }

    @Test
    fun `an Error, an interruption and a cancellation stand as they are`() {
        listOf(InterruptedException("i"), CancellationException("c"), StackOverflowError()).forEach {
            assertSame(it, assertFailsWith<Throwable> { refusingUnexpected("constant") { throw it } })
        }
    }

    @Test
    fun `only strict UTF-8 is read, a BOM is allowed, and the parser never prints to the error stream`() {
        val ok = validSuite.toByteArray()
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        assertEquals(1, JUnitReport.parse(bom + ok).size)
        assertEquals(2, KoverReport.parse(bom + validReport.toByteArray()).lines?.covered)
        // A lone high byte, a cut sequence, an overlong NUL, a surrogate and a five-byte form: none is UTF-8.
        val invalid = listOf(
            intArrayOf(0xFF), intArrayOf(0xC3), intArrayOf(0xC0, 0x80), intArrayOf(0xED, 0xA0, 0x80),
            intArrayOf(0xF8, 0x88, 0x80, 0x80, 0x80),
        ).map { bytes -> ByteArray(bytes.size) { bytes[it].toByte() } }
        val printed = errorOutput {
            invalid.forEach {
                assertEquals(junit, junitRefusal("<testsuite name=\"".toByteArray() + it + "\" time=\"1\"/>".toByteArray()))
                assertEquals(kover, koverRefusal("<report><!--".toByteArray() + it + "--></report>".toByteArray()))
            }
            // A malformed document, too, is refused without the JDK's own "[Fatal Error]" line.
            assertEquals(junit, junitRefusal("<testsuite name=s".toByteArray()))
            assertEquals(kover, koverRefusal("<report><a></report>".toByteArray()))
        }
        assertEquals("", printed)
    }

    @Test
    fun `a declaration is read only for XML 1_0 and UTF-8`() {
        val declare = { attributes: String -> """<?xml $attributes?>$validSuite""".toByteArray() }
        assertEquals(1, JUnitReport.parse(declare("""version="1.0" encoding="UTF-8"""")).size)
        assertEquals(1, JUnitReport.parse(declare("""version="1.0" encoding="utf-8"""")).size)
        assertEquals(1, JUnitReport.parse(declare("""version="1.0"""")).size)
        assertEquals(1, JUnitReport.parse(declare("""version="1.0" standalone="yes"""")).size)
        listOf(
            """version="1.1"""", """version="1.1" encoding="UTF-8"""", """version="1.0" encoding="UTF-16"""",
            """version="1.0" encoding="ISO-8859-1"""", """version="1.0" encoding="IBM037"""", """version="1.0" encoding="UTF-8x"""",
        ).forEach { assertEquals(junit, junitRefusal(declare(it)), it) }
        val report = { attributes: String -> """<?xml $attributes?>$validReport""".toByteArray() }
        assertEquals(2, KoverReport.parse(report("""version="1.0" encoding="UTF-8" standalone="yes"""")).lines?.covered)
        listOf("""version="1.1"""", """version="1.0" encoding="UTF-16"""").forEach { assertEquals(kover, koverRefusal(report(it)), it) }
    }

    @Test
    fun `only one declaration reaches the parser, at the start and saying 1_0 first, and no DOCTYPE with an internal subset`() {
        // A second declaration would switch the JDK to its XML 1.1 scanner (quadratic on line ends in an attribute value) while the
        // reader's version said 1.0: refused before the parser sees a character, a 1 MiB attribute of carriage returns or not.
        val returns = "\r".repeat(1 shl 20)
        val twice = """<?xml version="1.1"?><?xml version="1.0"?><testsuite name="s" time="1" x="$returns"/>"""
        assertEquals(junit, junitRefusal(twice.toByteArray()))
        listOf(
            """ <?xml version="1.0"?>$validSuite""",
            """<?xml encoding="UTF-8" version="1.0"?>$validSuite""",
            """<?xml version="1.0"?><?XML version="1.0"?>$validSuite""",
            """$validSuite<?xMl version="1.0"?>""",
            """<!DOCTYPE testsuite [<!ENTITY a "b">]>$validSuite""",
            """<!DOCTYPE testsuite [""",
            """<!DOCTYPE testsuite""",
        ).forEach { assertEquals(junit, junitRefusal(it.toByteArray()), it) }
        assertEquals("", errorOutput { junitRefusal("<!DOCTYPE testsuite [".toByteArray()) }, "a subset cut short is never parsed")
        assertEquals(1, JUnitReport.parse("<?xml version='1.0'?>$validSuite".toByteArray()).size)
        assertEquals(1, JUnitReport.parse("""<?xml-stylesheet href="a.xsl"?>$validSuite""".toByteArray()).size)
        val bracketLater = """<!DOCTYPE testsuite SYSTEM "t.dtd">""" +
            """<testsuite name="s[1]" time="1"><testcase name="t" time="0.5"/></testsuite>"""
        assertEquals("s[1]", JUnitReport.parse(bracketLater.toByteArray()).single().name)
        val jacoco = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
            """<!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">"""
        assertEquals(2, KoverReport.parse("$jacoco$validReport".toByteArray()).lines?.covered)
    }

    @Test
    fun `XML 1_1 cannot carry a control character into a name`() {
        val name = "a\u001Bb\u0085c\u0001d"
        val file = """<?xml version="1.1"?><testsuite name="$name" time="1"/>""".toByteArray()
        assertEquals(junit, junitRefusal(file))
    }
}
