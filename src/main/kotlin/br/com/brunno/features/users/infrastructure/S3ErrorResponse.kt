package br.com.brunno.features.users.infrastructure

import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

private const val NOT_FOUND = 404
private const val MAX_ERROR_BODY_BYTES = 16 * 1024
private val SAFE_ERROR_CODE = Regex("^[A-Za-z0-9._-]{1,64}$")

/** Only an unambiguous S3 Error document can turn a 404 into a successful cleanup. */
internal fun S3HttpResponse.isMissingKey(): Boolean = status == NOT_FOUND && parseS3ErrorCode() == "NoSuchKey"

/**
 * Extracts and validates the `<Error><Code>...</Code></Error>` value from an S3
 * XML error body without DTD or external entity resolution. Returns null if the
 * body is empty, oversized, malformed, ambiguous, or contains an unsafe code string.
 */
internal fun S3HttpResponse.parseS3ErrorCode(): String? {
    if (body.isEmpty() || body.size > MAX_ERROR_BODY_BYTES) return null
    val factory =
        XMLInputFactory.newDefaultFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
        }
    return try {
        val reader = factory.createXMLStreamReader(body.inputStream())
        try {
            reader.extractErrorCode()?.takeIf { SAFE_ERROR_CODE.matches(it) }
        } finally {
            reader.close()
        }
    } catch (_: XMLStreamException) {
        null
    }
}

private fun XMLStreamReader.extractErrorCode(): String? {
    var depth = 0
    var code: String? = null
    while (hasNext()) {
        when (next()) {
            XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> {
                return null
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
    return code
}
