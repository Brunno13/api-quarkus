package br.com.brunno.features.users.application

internal object JpegAvatarInspector {
    private const val SIGNATURE_SIZE = 2
    private const val SOI_SIZE = 2
    private const val MARKER_PREFIX = 0xFF
    private const val SOI_MARKER = 0xD8
    private const val FRAME_MIN_SIZE = 8
    private const val HEIGHT_OFFSET = 4
    private const val WIDTH_OFFSET = 6
    private const val SEGMENT_LENGTH_OFFSET = 3
    private const val SEGMENT_LENGTH_HEADER = 2

    private val SOF_MARKERS = setOf(0xC0, 0xC1, 0xC2)
    private val STANDALONE_MARKERS = setOf(0x01, 0xD0, 0xD1, 0xD2, 0xD3, 0xD4, 0xD5, 0xD6, 0xD7, 0xD8, 0xD9)

    fun matches(content: ByteArray): Boolean =
        content.size >= SIGNATURE_SIZE &&
            content[0] == MARKER_PREFIX.toByte() &&
            content[1] == SOI_MARKER.toByte()

    fun parse(content: ByteArray): ValidatedAvatarImage {
        var offset = SOI_SIZE
        while (offset + 1 < content.size) {
            if (content[offset] != MARKER_PREFIX.toByte()) fail("malformed JPEG marker")
            val marker = readMarker(content, ++offset)
            if (marker in SOF_MARKERS) return parseFrame(content, offset)
            if (marker in STANDALONE_MARKERS) continue
            offset = skipSegment(content, offset)
        }
        fail("JPEG has no frame header")
    }

    private fun readMarker(
        content: ByteArray,
        start: Int,
    ): Int {
        var offset = start
        var marker = content[offset].toInt() and MASK_BYTE
        while (marker == MARKER_PREFIX) {
            if (++offset >= content.size) fail("truncated JPEG")
            marker = content[offset].toInt() and MASK_BYTE
        }
        return marker
    }

    private fun parseFrame(
        content: ByteArray,
        markerOffset: Int,
    ): ValidatedAvatarImage {
        if (markerOffset + FRAME_MIN_SIZE > content.size) fail("truncated JPEG frame")
        return ValidatedAvatarImage(
            contentType = "image/jpeg",
            width = content.bigEndianShort(markerOffset + WIDTH_OFFSET),
            height = content.bigEndianShort(markerOffset + HEIGHT_OFFSET),
        )
    }

    private fun skipSegment(
        content: ByteArray,
        markerOffset: Int,
    ): Int {
        if (markerOffset + SEGMENT_LENGTH_OFFSET > content.size) fail("truncated JPEG segment")
        val segmentLength = content.bigEndianShort(markerOffset + 1)
        if (segmentLength < SEGMENT_LENGTH_HEADER) fail("malformed JPEG segment")
        return markerOffset + 1 + segmentLength
    }

    private fun fail(reason: String): Nothing = throw InvalidAvatarException(reason)
}
