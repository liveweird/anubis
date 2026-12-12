package ch.nokillswit.anubis.ci

import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

/**
 * The whole-project coverage of Kover's XML report (JaCoCo's format): the `<counter type="LINE|BRANCH" missed=".." covered="..">`
 * that are direct children of `<report>`. Read with StAX, the report is untrusted: its DOCTYPE (JaCoCo writes one) is skipped and
 * never fetched, so a reference to any entity but the five predefined ones (declared in the DOCTYPE or not, internal or external) is a
 * parse error, and the size and the depth are bounded (and so, by the size, the number of elements: at most about a million). The
 * size bound is [MAX_BYTES]: the parser holds an element's attributes and namespace declarations whole before it hands the element
 * over, so a count per element would come too late, and what a report can make the parser hold is bounded by its size instead
 * (measured on the JDK's parser: 16 MiB of `xmlns:` declarations in one element need over 300 MiB, 4 MiB about 135 MiB). The
 * largest report the family's repos write is 2.6 MiB (2026-12).
 * Anything wrong with the report is one constant [CiArtifactsException]: the file is never echoed.
 */
internal object KoverReport {
    const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_DEPTH = 64
    private const val MAX_DIGITS = 12
    private const val PROBLEM = "the Kover report in the artifact is not a valid JaCoCo-format report"

    /**
     * The report-level counters of [xml]; [CiArtifactsException] when it is no report, or states a counter twice or one that is not a
     * count.
     */
    fun parse(xml: ByteArray): CoverageReport {
        if (xml.size > MAX_BYTES) refuse()
        val counters = mutableMapOf<String, Coverage>()
        try {
            val reader = factory().createXMLStreamReader(ByteArrayInputStream(xml))
            try {
                walk(reader, counters)
            } finally {
                reader.close()
            }
        } catch (e: XMLStreamException) {
            throw CiArtifactsException(PROBLEM, e)
        }
        if (counters.isEmpty()) refuse()
        return CoverageReport(counters["LINE"], counters["BRANCH"])
    }

    private fun factory(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }

    private fun walk(reader: XMLStreamReader, counters: MutableMap<String, Coverage>) {
        var depth = 0
        while (reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    depth++
                    if (depth > MAX_DEPTH) refuse()
                    if (depth == 1 && reader.localName != "report") refuse()
                    if (depth == 2 && reader.localName == "counter") record(reader, counters)
                }
                XMLStreamConstants.END_ELEMENT -> depth--
            }
        }
    }

    private fun record(reader: XMLStreamReader, counters: MutableMap<String, Coverage>) {
        val type = reader.getAttributeValue(null, "type")
        if (type != "LINE" && type != "BRANCH") return
        val missed = count(reader.getAttributeValue(null, "missed"))
        val covered = count(reader.getAttributeValue(null, "covered"))
        if (counters.put(type, Coverage(covered, covered + missed)) != null) refuse()
    }

    private fun count(text: String?): Long =
        text?.takeIf { it.length <= MAX_DIGITS && it.all(Char::isAsciiDigit) }?.toLongOrNull() ?: refuse()

    private fun refuse(): Nothing = throw CiArtifactsException(PROBLEM)
}

private fun Char.isAsciiDigit() = this in '0'..'9'
