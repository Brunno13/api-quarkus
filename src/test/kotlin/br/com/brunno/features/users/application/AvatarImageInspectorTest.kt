package br.com.brunno.features.users.application

import br.com.brunno.support.png
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class AvatarImageInspectorTest {
    private fun reject(bytes: ByteArray) {
        assertThrows(InvalidAvatarException::class.java) { AvatarImageInspector.inspect(bytes) }
    }

    @Test
    fun `accepts complete PNG at dimension and byte limits`() {
        val image = png(4096, 4096)
        val limit = ProfileLimits.MAX_AVATAR_BYTES.toInt()
        val padding = chunk("ruSt", ByteArray(limit - image.size - 12))
        val padded = image.copyOfRange(0, 33) + padding + image.copyOfRange(33, image.size)
        assertEquals(ValidatedAvatarImage("image/png", 4096, 4096), AvatarImageInspector.inspect(padded))
        reject(padded + 0.toByte())
        reject(png(4097, 1))
        reject(png(1, 4097))
    }

    @Test
    fun `rejects all truncations bad CRC trailing bytes and other formats`() {
        val valid = png()
        for (size in valid.indices) reject(valid.copyOf(size))
        reject(valid + byteArrayOf(0))
        reject(valid.clone().apply { this[30] = 0 })
        reject("GIF89a".toByteArray() + ByteArray(30))
        reject(byteArrayOf(-1, -40, -1, -39))
        reject("RIFF0000WEBP".toByteArray())
    }

    @Test
    fun `rejects invalid chunks and bad scanlines even with correct checksums`() {
        val header = png().copyOf(33)
        val end = chunk("IEND", byteArrayOf())
        val valid = compressed(0, 0)

        fun image(data: ByteArray) = header + chunk("IDAT", data) + end
        assertEquals(1, AvatarImageInspector.inspect(image(valid)).width)
        reject(image(compressed(5, 0)))
        reject(image(compressed(0)))
        reject(image(compressed(0, 0, 0)))
        reject(image(valid + valid))
        reject(image(valid.copyOf(valid.size - 1)))
        reject(header + end)
        reject(header + chunk("acTL", ByteArray(8)) + chunk("IDAT", valid) + end)
        reject(header + chunk("IDAT", valid) + chunk("PLTE", ByteArray(3)) + end)
    }

    private fun compressed(vararg bytes: Byte): ByteArray =
        java.io
            .ByteArrayOutputStream()
            .apply { DeflaterOutputStream(this).use { it.write(bytes) } }
            .toByteArray()

    private fun chunk(
        type: String,
        data: ByteArray,
    ): ByteArray {
        val contents = type.toByteArray() + data
        val checksum = CRC32().apply { update(contents) }
        return ByteBuffer
            .allocate(contents.size + 8)
            .putInt(data.size)
            .put(contents)
            .putInt(checksum.value.toInt())
            .array()
    }
}
