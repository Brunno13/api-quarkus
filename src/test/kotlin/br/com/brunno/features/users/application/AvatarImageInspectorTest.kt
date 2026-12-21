package br.com.brunno.features.users.application

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class AvatarImageInspectorTest {
    @Test
    fun `accepts PNG header with declared dimensions`() {
        val result = AvatarImageInspector.inspect(png(640, 480))

        assertEquals("image/png", result.contentType)
        assertEquals(640, result.width)
        assertEquals(480, result.height)
    }

    @Test
    fun `accepts JPEG frame header`() {
        val result = AvatarImageInspector.inspect(jpeg(320, 240))

        assertEquals("image/jpeg", result.contentType)
        assertEquals(320, result.width)
        assertEquals(240, result.height)
    }

    @Test
    fun `accepts GIF header`() {
        val result = AvatarImageInspector.inspect(gif(100, 50))

        assertEquals("image/gif", result.contentType)
        assertEquals(100, result.width)
        assertEquals(50, result.height)
    }

    @Test
    fun `accepts WebP extended header`() {
        val result = AvatarImageInspector.inspect(webPExtended(800, 600))

        assertEquals("image/webp", result.contentType)
        assertEquals(800, result.width)
        assertEquals(600, result.height)
    }

    @Test
    fun `accepts WebP lossless header`() {
        val result = AvatarImageInspector.inspect(webPLossless(33, 17))

        assertEquals("image/webp", result.contentType)
        assertEquals(33, result.width)
        assertEquals(17, result.height)
    }

    @Test
    fun `accepts WebP lossy header`() {
        val result = AvatarImageInspector.inspect(webPLossy(128, 64))

        assertEquals("image/webp", result.contentType)
        assertEquals(128, result.width)
        assertEquals(64, result.height)
    }

    @Test
    fun `rejects empty content`() {
        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(ByteArray(0))
        }
    }

    @Test
    fun `rejects non-image content`() {
        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect("<html>not an image</html>".toByteArray())
        }
    }

    @Test
    fun `rejects content above the byte limit`() {
        val oversized = ByteArray(ProfileLimits.MAX_AVATAR_BYTES.toInt() + 1)
        png(1, 1).copyInto(oversized)

        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(oversized)
        }
    }

    @Test
    fun `rejects dimensions above the pixel limit`() {
        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(png(ProfileLimits.MAX_AVATAR_DIMENSION_PIXELS + 1, 10))
        }
    }

    @Test
    fun `rejects zero dimensions`() {
        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(png(0, 10))
        }
    }

    @Test
    fun `rejects PNG without IHDR`() {
        val malformed = png(10, 10).copyOf()
        malformed[12] = 'X'.code.toByte()

        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(malformed)
        }
    }

    @Test
    fun `rejects JPEG without frame header`() {
        assertThrows(InvalidAvatarException::class.java) {
            AvatarImageInspector.inspect(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()))
        }
    }

    private fun png(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(24)
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(bytes)
        bytes[11] = 13 // IHDR length
        "IHDR".toByteArray().copyInto(bytes, 12)
        putInt(bytes, 16, width)
        putInt(bytes, 20, height)
        return bytes
    }

    private fun jpeg(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(11)
        bytes[0] = 0xFF.toByte()
        bytes[1] = 0xD8.toByte()
        bytes[2] = 0xFF.toByte()
        bytes[3] = 0xC0.toByte()
        bytes[4] = 0x00
        bytes[5] = 0x11
        bytes[6] = 0x08
        putShort(bytes, 7, height)
        putShort(bytes, 9, width)
        return bytes
    }

    private fun gif(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(13)
        "GIF89a".toByteArray().copyInto(bytes)
        putShortLittle(bytes, 6, width)
        putShortLittle(bytes, 8, height)
        return bytes
    }

    private fun webPExtended(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(30)
        "RIFF".toByteArray().copyInto(bytes)
        "WEBP".toByteArray().copyInto(bytes, 8)
        "VP8X".toByteArray().copyInto(bytes, 12)
        putInt24(bytes, 24, width - 1)
        putInt24(bytes, 27, height - 1)
        return bytes
    }

    private fun webPLossless(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(25)
        "RIFF".toByteArray().copyInto(bytes)
        "WEBP".toByteArray().copyInto(bytes, 8)
        "VP8L".toByteArray().copyInto(bytes, 12)
        bytes[20] = 0x2F.toByte()
        val first = width - 1
        val second = height - 1
        bytes[21] = (first and 0xFF).toByte()
        bytes[22] = (((first shr 8) and 0x3F) or ((second and 0x03) shl 6)).toByte()
        bytes[23] = (((second shr 2) and 0xFF) or (((second shr 10) and 0x0F) shl 4)).toByte()
        bytes[24] = (((second shr 14) and 0x0F) or (0xC0)).toByte()
        return bytes
    }

    private fun webPLossy(
        width: Int,
        height: Int,
    ): ByteArray {
        val bytes = ByteArray(30)
        "RIFF".toByteArray().copyInto(bytes)
        "WEBP".toByteArray().copyInto(bytes, 8)
        "VP8 ".toByteArray().copyInto(bytes, 12)
        bytes[23] = 0x9D.toByte()
        bytes[24] = 0x01.toByte()
        bytes[25] = 0x2A.toByte()
        putShortLittle(bytes, 26, width)
        putShortLittle(bytes, 28, height)
        return bytes
    }

    private fun putInt(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun putShort(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putShortLittle(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
    }

    private fun putInt24(
        bytes: ByteArray,
        offset: Int,
        value: Int,
    ) {
        bytes[offset] = value.toByte()
        bytes[offset + 1] = (value ushr 8).toByte()
        bytes[offset + 2] = (value ushr 16).toByte()
    }
}
