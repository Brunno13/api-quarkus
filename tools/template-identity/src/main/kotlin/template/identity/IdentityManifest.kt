package template.identity

import com.fasterxml.jackson.core.JsonFactory
import com.fasterxml.jackson.core.JsonParser
import com.fasterxml.jackson.core.JsonToken
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

object IdentityManifest {
    private const val MAX_BYTES = 16 * 1024
    private const val INVALID_JSON = "Expected one JSON object with unique string fields"
    private val json = JsonFactory().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)

    fun read(path: Path): TemplateIdentity = parse(readBytes(path))

    internal fun readBytes(path: Path): ByteArray {
        require(Files.isRegularFile(path, NOFOLLOW_LINKS)) { "Expected a regular identity manifest" }
        return try {
            val bytes = Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(MAX_BYTES + 1) }
            require(bytes.size <= MAX_BYTES) { "Identity manifest exceeds 16 KiB" }
            bytes
        } catch (_: IOException) {
            throw IllegalArgumentException("Cannot read identity manifest")
        }
    }

    internal fun parse(bytes: ByteArray): TemplateIdentity =
        try {
            val content = bytes.decodeToString(throwOnInvalidSequence = true)
            json.createParser(content).use { TemplateIdentity(it.readFields()) }
        } catch (_: IOException) {
            // Parser errors may quote private input. Do not pass the original exception to the caller.
            throw IllegalArgumentException("Cannot read identity manifest as strict UTF-8 JSON")
        }

    private fun JsonParser.readFields(): Map<String, String> {
        require(nextToken() == JsonToken.START_OBJECT) { INVALID_JSON }
        val fields = mutableMapOf<String, String>()
        while (nextToken() != JsonToken.END_OBJECT) {
            require(currentToken() == JsonToken.FIELD_NAME) { INVALID_JSON }
            val key = currentName()
            require(nextToken() == JsonToken.VALUE_STRING) { INVALID_JSON }
            fields[key] = text
        }
        require(nextToken() == null) { INVALID_JSON }
        return fields
    }
}
