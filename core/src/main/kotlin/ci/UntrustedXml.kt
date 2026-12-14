package ch.nokillswit.anubis.ci

import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamReader

/**
 * The one StAX reader factory for every XML a CI sends (Kover's report, the JUnit files): the XML is untrusted, so its DOCTYPE is
 * skipped and never fetched, and no external entity or schema is ever resolved. A reference to any entity but the five predefined
 * ones (declared in the DOCTYPE or not, internal or external) is a parse error. The size and the depth are the caller's to bound.
 *
 * The bytes are decoded as strict UTF-8 here, before the parser sees a character (a BOM is dropped; a byte sequence that is not
 * UTF-8 is a refusal, and the parser never reports it on the process's error stream), and a declaration is read only when it says
 * XML 1.0 (1.1 allows control characters that 1.0 forbids) and UTF-8 (any other encoding is not what was decoded). Only elements and
 * attributes in no namespace are read ([plainName], [plainAttribute]).
 */
internal object UntrustedXml {
    private const val BOM = '﻿'
    private val DECLARATION = Regex("<\\?[xX][mM][lL](?=[\\s?])")
    private val VERSION_1_0 = Regex("<\\?xml\\s+version\\s*=\\s*(\"1\\.0\"|'1\\.0')")

    /**
     * What [use] answers over a reader of [xml]; the reader is closed after it. Anything wrong with the XML, and every exception the
     * parser throws, is a fresh [CiArtifactsException] of [problem] without a cause (see [refusingUnexpected]); a
     * [CiArtifactsException] [use] throws itself stands.
     */
    fun <T> read(xml: ByteArray, problem: String, use: (XMLStreamReader) -> T): T = refusingUnexpected(problem) {
        val text = decode(xml)
        if (!opensPlainly(text)) throw CiArtifactsException(problem)
        val reader = factory().createXMLStreamReader(StringReader(text))
        try {
            // The version was read before the parser ([opensPlainly]); the encoding a declaration names must be what was decoded.
            if (reader.characterEncodingScheme?.equals("UTF-8", ignoreCase = true) == false) {
                throw CiArtifactsException(problem)
            }
            use(reader)
        } finally {
            reader.close()
        }
    }

    /**
     * Whether [text] may reach the parser at all, read before it does, in linear time: at most one XML declaration (any `<?xml`, in
     * any case, is a declaration's target), at the very start and saying version 1.0 first, as the XML spec orders it; and no
     * DOCTYPE with an internal subset. A second declaration right behind the first would let a file say 1.1 to the JDK, which
     * then reads it with its XML 1.1 scanner (quadratic on line ends in an attribute value: 7 s a 4 MiB file), while the reader's
     * own `version` answers 1.0; an internal subset is never needed (Kover's DOCTYPE has none) and, cut short, makes the JDK print
     * on the process's error stream.
     */
    private fun opensPlainly(text: String): Boolean {
        val declarations = DECLARATION.findAll(text).take(2).map { it.range.first }.toList()
        val declared = when {
            declarations.isEmpty() -> true
            declarations.size > 1 || declarations.first() != 0 -> false
            else -> VERSION_1_0.matchesAt(text, 0)
        }
        return declared && !hasInternalSubset(text)
    }

    /** Whether [text]'s first DOCTYPE opens a `[` before its `>` (or before the end, when it has none). */
    private fun hasInternalSubset(text: String): Boolean {
        val doctype = text.indexOf("<!DOCTYPE")
        if (doctype < 0) return false
        val end = text.indexOf('>', doctype).takeIf { it >= 0 } ?: text.length
        return text.indexOf('[', doctype) in doctype until end
    }

    private fun decode(xml: ByteArray): String {
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(xml))
            .toString()
        return text.removePrefix(BOM.toString())
    }

    private fun factory(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }
}

/** The local name of the current element when it is in no namespace; null when it is in one (a reader treats it as unknown). */
internal fun XMLStreamReader.plainName(): String? = if (namespaceURI.orEmpty().isEmpty()) localName else null

/** The value of the current element's attribute [name] that is in no namespace: `a:name` is not `name`; null when there is none. */
internal fun XMLStreamReader.plainAttribute(name: String): String? = getAttributeValue("", name)
