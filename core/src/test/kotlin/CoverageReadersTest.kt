package ch.nokillswit.anubis

import ch.nokillswit.anubis.ci.CiArtifactsException
import ch.nokillswit.anubis.ci.Coverage
import ch.nokillswit.anubis.ci.CoverageSummary
import ch.nokillswit.anubis.ci.KoverReport
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class CoverageReadersTest {
    private val jacocoHead = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<!DOCTYPE report PUBLIC "-//JACOCO//DTD Report 1.1//EN" "report.dtd">""".trimMargin()
    private val kover = "the Kover report in the artifact is not a valid JaCoCo-format report"
    private val summary = "the coverage summary in the artifact is not a valid vitest coverage-summary.json"

    private fun xml(text: String) = KoverReport.parse(text.toByteArray())

    private fun refusedXml(text: String) = assertFailsWith<CiArtifactsException> { xml(text) }.message

    private fun json(text: String) = CoverageSummary.parse(text.toByteArray())

    private fun refusedJson(text: String) = assertFailsWith<CiArtifactsException> { json(text) }.message

    private fun Coverage?.shape() = this?.let { "${it.covered}/${it.total}" }

    @Test
    fun `the whole-project counters are the report's own children, with JaCoCo's DOCTYPE skipped`() {
        val report = xml(
            """$jacocoHead
            |<report name="x">
            |  <package name="p"><counter type="LINE" missed="99" covered="1"/><counter type="BRANCH" missed="9" covered="1"/>
            |    <class name="p/C"><counter type="LINE" missed="5" covered="5"/></class>
            |  </package>
            |  <counter type="INSTRUCTION" missed="1" covered="1"/>
            |  <counter type="BRANCH" missed="6" covered="14"/>
            |  <counter type="LINE" missed="12" covered="88"/>
            |</report>
            """.trimMargin(),
        )
        assertEquals("88/100", report.lines.shape())
        assertEquals("14/20", report.branches.shape())
        assertEquals(88.0, report.lines?.pct)
        assertEquals(70.0, report.branches?.pct)
    }

    @Test
    fun `a report with one of the two counters states only that one, and nothing to count is no percentage`() {
        val onlyLines = xml("""<report><counter type="LINE" missed="0" covered="3"/></report>""")
        assertEquals("3/3", onlyLines.lines.shape())
        assertNull(onlyLines.branches)
        val none = xml("""<report><counter type="LINE" missed="0" covered="0"/><counter type="BRANCH" missed="0" covered="0"/></report>""")
        assertEquals("0/0", none.lines.shape())
        assertNull(none.lines?.pct)
        assertNull(none.branches?.pct)
    }

    @Test
    fun `a DOCTYPE with entities is never expanded or fetched, and a reference to one is refused`() {
        val bomb = buildString {
            append("""<?xml version="1.0"?><!DOCTYPE report [<!ENTITY lol0 "lol">""")
            for (i in 1..9) append("<!ENTITY lol$i \"" + "&lol${i - 1};".repeat(10) + "\">")
            append("""]><report>&lol9;<counter type="LINE" missed="1" covered="2"/></report>""")
        }
        assertEquals(kover, refusedXml(bomb))
        val line = """<counter type="LINE" missed="1" covered="2"/>"""
        val external = """<?xml version="1.0"?><!DOCTYPE report [<!ENTITY x SYSTEM "file:///etc/passwd">]><report>&x;$line</report>"""
        assertEquals(kover, refusedXml(external))
        // An external DTD is not fetched (the port is nobody's), and the report still reads.
        val dtd = """<?xml version="1.0"?><!DOCTYPE report SYSTEM "http://127.0.0.1:9/x.dtd"><report>$line</report>"""
        assertEquals("2/3", xml(dtd).lines.shape())
    }

    @Test
    fun `a report that is not one is one constant refusal`() {
        listOf(
            "",
            "not xml",
            "<report><a></report>",
            "<report>",
            """<other><counter type="LINE" missed="1" covered="2"/></other>""",
            "<report/>",
            """<report><counter type="CLASS" missed="1" covered="2"/></report>""",
            """<report><counter type="LINE" covered="2"/></report>""",
            """<report><counter type="LINE" missed="1"/></report>""",
            """<report><counter type="LINE" missed="-1" covered="2"/></report>""",
            """<report><counter type="LINE" missed="1.5" covered="2"/></report>""",
            """<report><counter type="LINE" missed="x" covered="2"/></report>""",
            """<report><counter type="LINE" missed="1234567890123" covered="2"/></report>""",
            """<report><counter type="LINE" missed="" covered="2"/></report>""",
            """<report><counter type="LINE" missed="1" covered="2"/><counter type="LINE" missed="1" covered="2"/></report>""",
            """<report><counter type="BRANCH" missed="1" covered="2"/><counter type="BRANCH" missed="3" covered="4"/></report>""",
        ).forEach { assertEquals(kover, refusedXml(it), it) }
    }

    @Test
    fun `only elements and attributes in no namespace are read`() {
        val declared = """xmlns:a="urn:a""""
        // A namespaced attribute is no attribute of that name: a counter with only `a:missed` lacks it, and the plain one wins.
        assertEquals(kover, refusedXml("""<report $declared><counter type="LINE" a:missed="1" covered="2"/></report>"""))
        assertEquals(kover, refusedXml("""<report $declared><counter type="LINE" missed="1" a:covered="2"/></report>"""))
        assertEquals(
            "2/3",
            xml("""<report $declared><counter a:type="BRANCH" type="LINE" a:missed="9" missed="1" a:covered="9" covered="2"/></report>""")
                .lines.shape(),
        )
        assertNull(xml("""<report $declared><counter a:type="LINE" type="BRANCH" missed="1" covered="2"/></report>""").lines)
        // A counter that is only `a:type` is no LINE or BRANCH one, and a namespaced element is neither a report nor a counter.
        assertEquals(kover, refusedXml("""<report $declared><counter a:type="LINE" missed="1" covered="2"/></report>"""))
        assertEquals(kover, refusedXml("""<a:report $declared><counter type="LINE" missed="1" covered="2"/></a:report>"""))
        assertEquals(kover, refusedXml("""<report xmlns="urn:a"><counter type="LINE" missed="1" covered="2"/></report>"""))
        assertEquals(kover, refusedXml("""<report $declared><a:counter type="LINE" missed="1" covered="2"/></report>"""))
        assertEquals(
            "2/3",
            xml(
                """<report $declared><a:counter type="LINE" missed="9" covered="9"/>
                |<counter type="LINE" missed="1" covered="2"/></report>
                """.trimMargin(),
            ).lines.shape(),
        )
    }

    @Test
    fun `a report nested past 64 elements is refused, one at the bound is read, and a report as wide as the size bound allows is read`() {
        val line = """<counter type="LINE" missed="1" covered="2"/>"""
        val deep = { depth: Int -> "<report>" + "<a>".repeat(depth - 1) + "</a>".repeat(depth - 1) + line + "</report>" }
        assertEquals("2/3", xml(deep(64)).lines.shape())
        assertEquals(kover, refusedXml(deep(65)))
        // The most elements the size bound lets in: a million of `<a/>`.
        val wide = "<report>" + "<a/>".repeat((KoverReport.MAX_BYTES - 100) / 4) + line + "</report>"
        assertEquals("2/3", xml(wide).lines.shape())
    }

    @Test
    fun `a report over 4 MiB is refused unread, and one at the bound is read`() {
        val line = """<counter type="LINE" missed="1" covered="2"/>"""
        val padded = { size: Int ->
            val body = "<report>$line</report>"
            (body + " ".repeat(size - body.length)).toByteArray()
        }
        assertEquals("2/3", KoverReport.parse(padded(KoverReport.MAX_BYTES)).lines.shape())
        assertEquals(kover, assertFailsWith<CiArtifactsException> { KoverReport.parse(padded(KoverReport.MAX_BYTES + 1)) }.message)
        // Four MiB of namespace declarations on one element, the heaviest shape the parser takes, is read (the JDK's own parser).
        val declarations = buildString {
            append("<report ")
            var i = 0
            while (length < KoverReport.MAX_BYTES - 200) append("xmlns:p").append((i++).toString(36)).append("=\"u\" ")
            append(">$line</report>")
        }
        assertEquals("2/3", KoverReport.parse(declarations.toByteArray()).lines.shape())
    }

    @Test
    fun `the summary's total lines and branches give the share, computed from the counts and not from pct`() {
        val read = json(
            """{"total":{"lines":{"total":200,"covered":150,"skipped":0,"pct":1},"statements":{"total":9,"covered":9,"pct":100},
            |"branches":{"total":50,"covered":30,"skipped":0,"pct":"Unknown"}},"src/a.ts":{"lines":{"total":1,"covered":1,"pct":100}}}
            """.trimMargin(),
        )
        assertEquals("150/200", read.lines.shape())
        assertEquals(75.0, read.lines?.pct)
        assertEquals(60.0, read.branches?.pct)
    }

    @Test
    fun `a summary with no branches, or nothing to count, states what it has`() {
        val noBranches = json("""{"total":{"lines":{"total":4,"covered":1}}}""")
        assertEquals("1/4", noBranches.lines.shape())
        assertNull(noBranches.branches)
        val unknown = """{"total":0,"covered":0,"pct":"Unknown"}"""
        val empty = json("""{"total":{"lines":$unknown,"branches":$unknown}}""")
        assertNull(empty.lines?.pct)
        assertNull(empty.branches?.pct)
        val bare = json("""{"total":{}}""")
        assertNull(bare.lines)
        assertNull(bare.branches)
    }

    @Test
    fun `a summary that is not one is one constant refusal`() {
        listOf(
            "",
            "not json",
            "[]",
            "{}",
            """{"total":[]}""",
            """{"total":{"lines":{"total":"many","covered":1}}}""",
            """{"total":{"lines":{"total":1}}}""",
            """{"total":{"lines":{"total":1,"covered":2}}}""",
            """{"total":{"lines":{"total":-1,"covered":-2}}}""",
            """{"total":{"branches":{"total":3,"covered":-1}}}""",
            """{"total":{"lines":{"total":1,"covered":1}""",
        ).forEach { assertEquals(summary, refusedJson(it), it) }
    }
}
