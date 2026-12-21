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
        reject(header + chunk("iCCP", ByteArray(8)) + chunk("IDAT", valid) + end)
        reject(header + chunk("acTL", ByteArray(8)) + chunk("IDAT", valid) + end)
        reject(header + chunk("IDAT", valid) + chunk("PLTE", ByteArray(3)) + end)
    }

    @Test
    fun `validates grayscale RGB and RGBA at eight and sixteen bits`() {
        val transparent = chunk("tRNS", ByteArray(6))
        for (depth in listOf(8, 16)) {
            for ((color, channels) in mapOf(0 to 1, 2 to 3, 4 to 2, 6 to 4)) {
                val row = ByteArray(1 + channels * depth / 8)
                val prefix = header(color, depth)
                assertEquals(1, AvatarImageInspector.inspect(prefix + pixels(row)).width)
                reject(prefix + pixels(row.copyOf(row.size - 1)))
                if (color == 2) {
                    AvatarImageInspector.inspect(prefix + transparent + pixels(row))
                } else {
                    reject(prefix + transparent + pixels(row))
                }
            }
        }
        AvatarImageInspector.inspect(header(0, 8) + chunk("tRNS", ByteArray(2)) + pixels(ByteArray(2)))
    }

    @Test
    fun `indexed transparency and all scanline filters respect palette size`() {
        val start = header(3, 8)
        val palette = chunk("PLTE", byteArrayOf(0, 0, 0, -1, -1, -1))
        val image = start + palette + chunk("tRNS", byteArrayOf(0, -1))
        for (filter in 0..4) {
            AvatarImageInspector.inspect(image + pixels(byteArrayOf(filter.toByte(), 1)))
            reject(image + pixels(byteArrayOf(filter.toByte(), 2)))
        }
        val pixel = pixels(byteArrayOf(0, 0))
        reject(start + pixel)
        reject(start + chunk("PLTE", ByteArray(4)) + pixel)
        reject(start + palette + chunk("tRNS", ByteArray(3)) + pixel)
        reject(start + palette + palette + pixel)
        reject(header(3, 1) + chunk("PLTE", ByteArray(9)) + pixel)
        val filtered = header(3, 8, 2, 2) + palette
        AvatarImageInspector.inspect(filtered + pixels(byteArrayOf(0, 1, 1, 4, 0, 0)))
        reject(filtered + pixels(byteArrayOf(0, 1, 1, 4, 0, 1)))
    }

    @Test
    fun `reads all Adam7 passes from an interlaced PNG`() {
        val image = java.awt.image.BufferedImage(17, 19, java.awt.image.BufferedImage.TYPE_INT_ARGB)
        val buffer = java.io.ByteArrayOutputStream()
        val writer =
            javax.imageio.ImageIO
                .getImageWritersByFormatName("png")
                .next()
        try {
            javax.imageio.stream.MemoryCacheImageOutputStream(buffer).use { output ->
                writer.output = output
                val options = writer.defaultWriteParam
                options.progressiveMode = javax.imageio.ImageWriteParam.MODE_DEFAULT
                writer.write(null, javax.imageio.IIOImage(image, null, null), options)
            }
        } finally {
            writer.dispose()
        }
        val bytes = buffer.toByteArray()
        assertEquals(1, bytes[28].toInt())
        assertEquals(ValidatedAvatarImage("image/png", 17, 19), AvatarImageInspector.inspect(bytes))
    }

    private fun header(
        color: Int,
        depth: Int,
        width: Int = 1,
        height: Int = 1,
    ): ByteArray {
        val info =
            ByteBuffer
                .allocate(13)
                .putInt(width)
                .putInt(height)
                .put(depth.toByte())
                .put(color.toByte())
        return png().copyOf(8) + chunk("IHDR", info.array())
    }

    private fun pixels(data: ByteArray) = chunk("IDAT", compressed(*data)) + chunk("IEND", byteArrayOf())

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
