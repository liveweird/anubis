package ch.nokillswit.anubis.ci

import ch.nokillswit.anubis.model.plainText
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamReader

/** One test of a [JUnitSuite]: its [name] and how long it took, in whole milliseconds. */
internal class JUnitCase(val name: String, val millis: Long)

/**
 * One test class of a JUnit XML file: its [name], the time the file states for it in whole milliseconds, when it [started] (the
 * file's optional `timestamp`, in UTC, with a fraction of a second; null when the file has none or only to the second) and its tests.
 */
internal class JUnitSuite(val name: String, val millis: Long, val started: Instant?, val cases: List<JUnitCase>)

/**
 * The classes and tests of one JUnit XML file (`TEST-<class>.xml`, as Gradle writes it): the root is a `<testsuite>` (a class) or a
 * `<testsuites>` whose direct `<testsuite>` children are the classes; a class holds its `<testcase>` children, each with a `name`
 * and a `time`. Everything else (`properties`, `system-out`, `system-err`, `skipped`, `failure`, the attributes `classname`,
 * `tests`, `failures` and the rest) is not read, and no text or CDATA is ever read, so a test's log can neither count nor break the
 * file: a test belongs to the suite it sits in, and a skipped or failed one counts like any other.
 *
 * The file is untrusted and the reader strict: anything unexpected is one constant [CiArtifactsException] without a cause, never a
 * guess (a wrong PASS is worse than an `ERROR`), and the file is never echoed. Read with StAX through [UntrustedXml] (strict UTF-8,
 * XML 1.0, no DOCTYPE, no entity but the five predefined ones), at most [MAX_BYTES] and 64 levels deep. Only elements and attributes
 * in no namespace are read: `<a:testsuite>` is an unknown element and `a:time` is no `time`. A `<testsuite>` anywhere but the root
 * or a root `<testsuites>`'s direct child, a `<testcase>` that is not a direct child of a `<testsuite>`, a suite or a test with no
 * `name` or no `time`, and a `time` that is not plain decimal seconds (`[0-9]{1,7}` and an optional dot with `[0-9]{1,9}`: no sign,
 * exponent, separator, `NaN`, `Infinity` or digit but ASCII) are refused. A time is kept in whole milliseconds, half up; a name is
 * cut at [MAX_NAME] characters. A suite's `timestamp` is optional (Gradle writes the start of the class, in UTC; Gradle 9 with
 * milliseconds and a `Z`, older ones with neither): absent it is null, present it is `yyyy-MM-ddTHH:mm:ss`, then an optional dot with
 * `[0-9]{1,9}` and an optional `Z`, read as UTC, and a text that is not that or not a real date is refused like a bad `time`. A
 * `timestamp` to the second only (no fraction: older Gradle) is read but kept as no start, since it cannot tell classes apart.
 * The pilots' largest file is 0.64 MB (2026-12): a class that logs over 4 MiB is an `ERROR` that says so.
 */
internal object JUnitReport {
    const val MAX_BYTES = 4 * 1024 * 1024
    const val MAX_NAME = 160
    private const val MAX_DEPTH = 64
    const val PROBLEM =
        "a TEST-*.xml in the artifact is not a valid JUnit report: every suite and test needs a name and a time in plain seconds, " +
            "and a suite's timestamp, when it has one, a date and time in UTC"
    const val TOO_LARGE = "a TEST-*.xml in the artifact is over 4 MiB, the most that is read of one"
    private const val SUITE = "testsuite"
    private const val SUITES = "testsuites"
    private const val CASE = "testcase"
    private const val MILLIS_SCALE = 3
    private val TIME = Regex("[0-9]{1,7}(\\.[0-9]{1,9})?")
    private val TIMESTAMP = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?Z?")

    /** The classes of [xml], in file order; [CiArtifactsException] when it is no JUnit report, or is too large. */
    fun parse(xml: ByteArray): List<JUnitSuite> {
        if (xml.size > MAX_BYTES) throw CiArtifactsException(TOO_LARGE)
        return UntrustedXml.read(xml, PROBLEM) { Walk(it).suites() }
    }

    private fun refuse(): Nothing = throw CiArtifactsException(PROBLEM)

    /** A class that is being read: its name, its time and the tests seen so far. */
    private class Open(val name: String, val millis: Long, val started: Instant?) {
        val cases = mutableListOf<JUnitCase>()
    }

    /** The walk over [reader]: [suiteDepth] is the depth of a `<testsuite>` (1 under a `<testsuite>` root, 2 under `<testsuites>`). */
    private class Walk(private val reader: XMLStreamReader) {
        private val suites = mutableListOf<JUnitSuite>()
        private var depth = 0
        private var suiteDepth = 0
        private var open: Open? = null

        fun suites(): List<JUnitSuite> {
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> start(reader.plainName())
                    XMLStreamConstants.END_ELEMENT -> end()
                }
            }
            return suites
        }

        private fun start(name: String?) {
            depth++
            if (depth > MAX_DEPTH) refuse()
            if (depth == 1) {
                suiteDepth = when (name) {
                    SUITE -> 1
                    SUITES -> 2
                    else -> refuse()
                }
            }
            when (name) {
                SUITE -> {
                    if (depth != suiteDepth) refuse()
                    open = Open(clamp(text("name")), millis(text("time")), started(reader.plainAttribute("timestamp")))
                }
                CASE -> {
                    val suite = open?.takeIf { depth == suiteDepth + 1 } ?: refuse()
                    suite.cases += JUnitCase(clamp(text("name")), millis(text("time")))
                }
            }
        }

        private fun end() {
            if (depth == suiteDepth) {
                open?.let { suites += JUnitSuite(it.name, it.millis, it.started, it.cases) }
                open = null
            }
            depth--
        }

        private fun text(attribute: String): String = reader.plainAttribute(attribute) ?: refuse()
    }

    private fun millis(time: String): Long {
        if (!TIME.matches(time)) refuse()
        return BigDecimal(time).movePointRight(MILLIS_SCALE).setScale(0, RoundingMode.HALF_UP).toLong()
    }

    private fun started(timestamp: String?): Instant? {
        if (timestamp == null) return null
        if (!TIMESTAMP.matches(timestamp)) refuse()
        val start = try {
            LocalDateTime.parse(timestamp.removeSuffix("Z")).toInstant(ZoneOffset.UTC)
        } catch (_: DateTimeException) {
            // A well-formed text that is no date (month 13, the 30th of February, hour 24).
            refuse()
        }
        // A start to the second is not precise enough to tell classes apart: it is no start.
        return start.takeIf { '.' in timestamp }
    }

    /**
     * Never splits a surrogate pair (the rule of `Finding`'s message, at [MAX_NAME]): a lone half is not text. The name is made plain
     * ([plainText]) after the cut, so a control or format character of the file is never held, even where no `Finding` carries it.
     */
    private fun clamp(name: String): String {
        if (name.length <= MAX_NAME) return plainText(name)
        val cut = if (name[MAX_NAME - 2].isHighSurrogate()) MAX_NAME - 2 else MAX_NAME - 1
        return plainText(name.take(cut)) + "…"
    }
}
