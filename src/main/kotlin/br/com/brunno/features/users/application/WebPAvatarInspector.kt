package br.com.brunno.features.users.application

internal const val WEBP_LOSSLESS_WIDTH_MASK = 0x3F
internal const val WEBP_LOSSLESS_HEIGHT_MASK = 0x0F

internal object WebPAvatarInspector {
    private const val HEADER_SIZE = 12
    private const val FORMAT_OFFSET = 8
    private const val CHUNK_OFFSET = 12
    private const val CHUNK_TYPE_LENGTH = 4
    private const val CHUNK_HEADER_SIZE = 20
    private const val EXTENDED_WIDTH_OFFSET = 24
    private const val EXTENDED_HEIGHT_OFFSET = 27
    private const val EXTENDED_DIMENSIONS_END = 30
    private const val LOSSY_FRAME_OFFSET = 20
    private const val FRAME_TAG_SIZE = 3
    private const val LOSSY_WIDTH_OFFSET = 3
    private const val LOSSY_HEIGHT_OFFSET = 5
    private const val LOSSY_DIMENSIONS_END = 30
    private const val LOSSLESS_SIGNATURE_OFFSET = 20
    private const val LOSSLESS_DIMENSION_BYTES = 5
    private const val LOSSLESS_SIGNATURE = 0x2F
    private const val LOSSLESS_HEIGHT_SHIFT_LOW = 6
    private const val LOSSLESS_HEIGHT_SHIFT_HIGH = 10
    private val LOSSY_START_CODE = byteArrayOf(0x9D.toByte(), 0x01, 0x2A)

    fun matches(content: ByteArray): Boolean =
        content.size >= HEADER_SIZE &&
            content.startsWithAscii("RIFF") &&
            content.startsWithAscii("WEBP", FORMAT_OFFSET)

    fun parse(content: ByteArray): ValidatedAvatarImage {
        if (content.size < CHUNK_HEADER_SIZE) fail("truncated WebP")
        return when (content.readAscii(CHUNK_OFFSET, CHUNK_TYPE_LENGTH)) {
            "VP8X" -> parseExtended(content)
            "VP8 " -> parseLossy(content)
            "VP8L" -> parseLossless(content)
            else -> fail("unsupported WebP variant")
        }
    }

    private fun parseExtended(content: ByteArray): ValidatedAvatarImage {
        if (content.size < EXTENDED_DIMENSIONS_END) fail("truncated WebP extended header")
        return ValidatedAvatarImage(
            contentType = "image/webp",
            width = content.readWebP24Bit(EXTENDED_WIDTH_OFFSET) + 1,
            height = content.readWebP24Bit(EXTENDED_HEIGHT_OFFSET) + 1,
        )
    }

    private fun parseLossy(content: ByteArray): ValidatedAvatarImage {
        val startCodeOffset = LOSSY_FRAME_OFFSET + FRAME_TAG_SIZE
        if (content.size < LOSSY_DIMENSIONS_END || !hasStartCode(content, startCodeOffset)) {
            fail("malformed WebP lossy header")
        }
        return ValidatedAvatarImage(
            contentType = "image/webp",
            width = content.readWebP14Bit(startCodeOffset + LOSSY_WIDTH_OFFSET),
            height = content.readWebP14Bit(startCodeOffset + LOSSY_HEIGHT_OFFSET),
        )
    }

    private fun hasStartCode(
        content: ByteArray,
        offset: Int,
    ): Boolean =
        content[offset] == LOSSY_START_CODE[0] &&
            content[offset + 1] == LOSSY_START_CODE[1] &&
            content[offset + 2] == LOSSY_START_CODE[2]

    private fun parseLossless(content: ByteArray): ValidatedAvatarImage {
        val offset = LOSSLESS_SIGNATURE_OFFSET
        val validSignature =
            content.size >= offset + LOSSLESS_DIMENSION_BYTES && content[offset] == LOSSLESS_SIGNATURE.toByte()
        if (!validSignature) fail("malformed WebP lossless header")
        val first = content[offset + 1].toInt() and MASK_BYTE
        val second = content[offset + 2].toInt() and MASK_BYTE
        val third = content[offset + 3].toInt() and MASK_BYTE
        val fourth = content[offset + 4].toInt() and MASK_BYTE
        val width = (first or ((second and WEBP_LOSSLESS_WIDTH_MASK) shl BYTE_SHIFT)) + 1
        val height =
            (
                (second shr LOSSLESS_HEIGHT_SHIFT_LOW) or
                    (third shl 2) or
                    ((fourth and WEBP_LOSSLESS_HEIGHT_MASK) shl LOSSLESS_HEIGHT_SHIFT_HIGH)
            ) + 1
        return ValidatedAvatarImage("image/webp", width, height)
    }

    private fun fail(reason: String): Nothing = throw InvalidAvatarException(reason)
}
