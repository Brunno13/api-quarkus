package br.com.brunno.features.users.application

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** All chunk lengths are bounded by the input, including the CRC and type. */
internal class PngAvatarInspector(
    private val content: ByteArray,
) {
    private val input = ByteBuffer.wrap(content)
    private val compressed = ByteArrayOutputStream()
    private var palette = 0
    private var dataEnded = false
    private var transparency = false

    fun inspect(): ValidatedAvatarImage {
        validPng(input.long == PNG_SIGNATURE)
        val header = chunk()
        validPng(header.type == "IHDR" && header.length == HEADER_LENGTH)
        val format = PngFormat(ByteBuffer.wrap(content, header.offset, header.length))
        while (true) {
            val part = chunk()
            if (part.type == "IEND") {
                validPng(part.length == 0 && !input.hasRemaining())
                break
            }
            consume(part, format)
        }
        format.verifyPixels(compressed.toByteArray(), palette)
        return ValidatedAvatarImage("image/png", format.width, format.height)
    }

    private fun consume(
        part: Chunk,
        format: PngFormat,
    ) {
        if (part.type != "IDAT" && compressed.size() > 0) dataEnded = true
        when (part.type) {
            "PLTE" -> {
                validPng(!transparency && palette == 0 && compressed.size() == 0)
                palette = format.paletteSize(part.length)
            }

            "tRNS" -> {
                validPng(!transparency && compressed.size() == 0)
                format.checkTransparency(part.length, palette)
                transparency = true
            }

            "IDAT" -> {
                validPng(!dataEnded && (!format.indexed || palette > 0))
                compressed.write(content, part.offset, part.length)
            }

            // Reject unknown critical chunks, animation and alternate compressed payloads.
            else -> {
                validPng(part.type.first().isLowerCase() && part.type !in UNSUPPORTED)
            }
        }
    }

    private fun chunk(): Chunk {
        val length = input.int
        validPng(length in 0..(input.remaining() - CHUNK_OVERHEAD))
        val start = input.position()
        val type = String(content, start, TYPE_LENGTH, Charsets.US_ASCII)
        validPng(TYPE.matches(type))
        val offset = start + TYPE_LENGTH
        input.position(offset + length)
        val crc = CRC32()
        crc.update(content, start, TYPE_LENGTH + length)
        validPng(crc.value.toInt() == input.int)
        return Chunk(type, offset, length)
    }

    private data class Chunk(
        val type: String,
        val offset: Int,
        val length: Int,
    )

    private companion object {
        val PNG_SIGNATURE = 0x89504E470D0A1A0AuL.toLong()
        const val HEADER_LENGTH = 13
        const val CHUNK_OVERHEAD = 8
        const val TYPE_LENGTH = 4
        val TYPE = Regex("[A-Za-z]{2}[A-Z][A-Za-z]")
        val UNSUPPORTED = setOf("acTL", "fcTL", "fdAT", "zTXt", "iTXt", "iCCP")
    }
}
