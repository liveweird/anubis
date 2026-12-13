package ch.nokillswit.anubis.ci

import java.io.ByteArrayInputStream
import javax.xml.XMLConstants
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamReader

/**
 * The one StAX reader factory for every XML a CI sends (Kover's report, the JUnit files): the XML is untrusted, so its DOCTYPE is
 * skipped and never fetched, and no external entity or schema is ever resolved. A reference to any entity but the five predefined
 * ones (declared in the DOCTYPE or not, internal or external) is a parse error. The size and the depth are the caller's to bound.
 */
internal object UntrustedXml {
    /** A reader over [xml]; opening it can throw an `XMLStreamException`, so a caller opens it inside its `try`. */
    fun reader(xml: ByteArray): XMLStreamReader = factory().createXMLStreamReader(ByteArrayInputStream(xml))

    private fun factory(): XMLInputFactory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
    }
}
