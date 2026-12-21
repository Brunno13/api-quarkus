package br.com.brunno.features.users.infrastructure

import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

private const val NOT_FOUND = 404

/** Only an unambiguous S3 Error document can turn a 404 into a successful cleanup. */
internal fun S3HttpResponse.isMissingKey(): Boolean {
    if (status != NOT_FOUND || body.isEmpty()) return false
    val factory =
        XMLInputFactory.newDefaultFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }
    return try {
        val reader = factory.createXMLStreamReader(body.inputStream())
        try {
            reader.hasMissingKeyCode()
        } finally {
            reader.close()
        }
    } catch (_: XMLStreamException) {
        false
    }
}

private fun XMLStreamReader.hasMissingKeyCode(): Boolean {
    var depth = 0
    var code: String? = null
    while (hasNext()) {
        when (next()) {
            XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> {
                return false
            }

            XMLStreamConstants.START_ELEMENT -> {
                depth++
                if (depth == 1 && localName != "Error") throw XMLStreamException("Unexpected root")
                if (localName == "Code") {
                    if (depth != 2 || code != null) throw XMLStreamException("Invalid code")
                    code = elementText.trim()
                    depth--
                }
            }

            XMLStreamConstants.END_ELEMENT -> {
                depth--
            }
        }
    }
    return code == "NoSuchKey"
}
