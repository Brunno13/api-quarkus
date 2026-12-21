package br.com.brunno.features.users.application

import java.nio.ByteBuffer
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream
import kotlin.math.abs

/** Inflate one scanline at a time, with bounds derived from IHDR and the Adam7 passes. */
internal class PngFormat(
    header: ByteBuffer,
) {
    val width = header.int
    val height = header.int
    private val depth = header.get().toInt()
    private val color = header.get().toInt()
    val indexed = color == INDEXED
    private val channels = CHANNELS[color] ?: throw InvalidAvatarException("invalid color type")
    private val interlaced: Boolean

    init {
        val range = 1..ProfileLimits.MAX_AVATAR_DIMENSION_PIXELS
        validPng(width in range && height in range)
        validPng(depth in DEPTHS.getValue(color))
        validPng(header.short.toInt() == 0)
        val method = header.get().toInt()
        validPng(method in 0..1)
        interlaced = method == 1
    }

    fun paletteSize(length: Int): Int {
        val size = length / RGB_BYTES
        validPng(color == RGB || color == RGBA || indexed)
        validPng(length % RGB_BYTES == 0 && size in 1..MAX_PALETTE)
        validPng(!indexed || size <= (1 shl depth))
        return size
    }

    fun checkTransparency(
        length: Int,
        palette: Int,
    ) {
        validPng(
            when (color) {
                INDEXED -> length in 1..palette
                GRAY, RGB -> length == channels * 2
                else -> false
            },
        )
    }

    fun verifyPixels(
        data: ByteArray,
        palette: Int,
    ) {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            InflaterInputStream(byteArrayOf().inputStream(), inflater).use { stream ->
                verifyPasses(stream, palette)
                validPng(stream.read() == -1 && inflater.finished() && inflater.remaining == 0)
            }
        } finally {
            inflater.end()
        }
    }

    private fun verifyPasses(
        stream: InflaterInputStream,
        palette: Int,
    ) {
        val passes = if (interlaced) ADAM7 else SINGLE_PASS
        for (pass in passes) {
            with(pass) {
                if (width > x && height > y) {
                    readPass(stream, (width - x + dx - 1) / dx, (height - y + dy - 1) / dy, palette)
                }
            }
        }
    }

    private fun readPass(
        stream: InflaterInputStream,
        columns: Int,
        rows: Int,
        palette: Int,
    ) {
        val bytes = (columns * channels * depth + Byte.SIZE_BITS - 1) / Byte.SIZE_BITS
        val row = ByteArray(bytes)
        val previous = ByteArray(bytes)
        repeat(rows) {
            val filter = stream.read()
            validPng(filter in 0..PAETH)
            validPng(stream.readNBytes(row, 0, bytes) == bytes)
            if (indexed && palette < (1 shl depth)) {
                unfilter(row, previous, filter)
                repeat(columns) { column ->
                    val shift = Byte.SIZE_BITS - depth - column * depth % Byte.SIZE_BITS
                    val index = row[column * depth / Byte.SIZE_BITS].toInt() ushr shift
                    validPng((index and ((1 shl depth) - 1)) < palette)
                }
                row.copyInto(previous)
            }
        }
    }

    private fun unfilter(
        row: ByteArray,
        previous: ByteArray,
        filter: Int,
    ) {
        for (i in row.indices) {
            val left = if (i == 0) 0 else row[i - 1].toUByte().toInt()
            val up = previous[i].toUByte().toInt()
            val corner = if (i == 0) 0 else previous[i - 1].toUByte().toInt()
            val delta =
                when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    PAETH -> paeth(left, up, corner)
                    else -> (left + up) / 2
                }
            row[i] = (row[i] + delta).toByte()
        }
    }

    private fun paeth(
        left: Int,
        up: Int,
        corner: Int,
    ): Int {
        val a = abs(up - corner)
        val b = abs(left - corner)
        val c = abs(left + up - 2 * corner)
        return when {
            a <= b && a <= c -> left
            b <= c -> up
            else -> corner
        }
    }

    private data class Pass(
        val x: Int,
        val y: Int,
        val dx: Int,
        val dy: Int,
    )

    private companion object {
        const val GRAY = 0
        const val RGB = 2
        const val INDEXED = 3
        const val GRAY_ALPHA = 4
        const val RGBA = 6
        const val RGB_BYTES = 3
        const val MAX_PALETTE = 256
        const val PAETH = 4
        val CHANNELS = mapOf(GRAY to 1, RGB to 3, INDEXED to 1, GRAY_ALPHA to 2, RGBA to 4)
        val STANDARD = setOf(8, 16)
        val INDEX_DEPTHS = setOf(1, 2, 4, 8)
        val DEPTHS =
            mapOf(
                GRAY to INDEX_DEPTHS + STANDARD,
                INDEXED to INDEX_DEPTHS,
                RGB to STANDARD,
                GRAY_ALPHA to STANDARD,
                RGBA to STANDARD,
            )
        val SINGLE_PASS = listOf(Pass(0, 0, 1, 1))
        val ADAM7 =
            listOf(
                Pass(0, 0, 8, 8),
                Pass(4, 0, 8, 8),
                Pass(0, 4, 4, 8),
                Pass(2, 0, 4, 4),
                Pass(0, 2, 2, 4),
                Pass(1, 0, 2, 2),
                Pass(0, 1, 1, 2),
            )
    }
}
