package br.com.brunno.features.users.application

internal const val MASK_BYTE = 0xFF
internal const val BYTE_SHIFT = 8
internal const val WORD_HIGH_SHIFT = 16
internal const val DWORD_HIGH_SHIFT = 24
internal const val BYTE_OFFSET_3 = 3

internal fun ByteArray.startsWithAscii(
    text: String,
    offset: Int = 0,
): Boolean {
    if (size < offset + text.length) return false
    return text.indices.all { get(offset + it) == text[it].code.toByte() }
}

internal fun ByteArray.readAscii(
    offset: Int,
    length: Int,
): String = (offset until offset + length).joinToString("") { (get(it).toInt() and MASK_BYTE).toChar().toString() }

internal fun ByteArray.bigEndianInt(offset: Int): Int =
    ((get(offset).toInt() and MASK_BYTE) shl DWORD_HIGH_SHIFT) or
        ((get(offset + 1).toInt() and MASK_BYTE) shl WORD_HIGH_SHIFT) or
        ((get(offset + 2).toInt() and MASK_BYTE) shl BYTE_SHIFT) or
        (get(offset + BYTE_OFFSET_3).toInt() and MASK_BYTE)

internal fun ByteArray.bigEndianShort(offset: Int): Int =
    ((get(offset).toInt() and MASK_BYTE) shl BYTE_SHIFT) or (get(offset + 1).toInt() and MASK_BYTE)

internal fun ByteArray.littleEndianShort(offset: Int): Int =
    (get(offset).toInt() and MASK_BYTE) or ((get(offset + 1).toInt() and MASK_BYTE) shl BYTE_SHIFT)

internal fun ByteArray.readWebP24Bit(offset: Int): Int =
    (get(offset).toInt() and MASK_BYTE) or
        ((get(offset + 1).toInt() and MASK_BYTE) shl BYTE_SHIFT) or
        ((get(offset + 2).toInt() and MASK_BYTE) shl WORD_HIGH_SHIFT)

internal fun ByteArray.readWebP14Bit(offset: Int): Int =
    (get(offset).toInt() and MASK_BYTE) or ((get(offset + 1).toInt() and WEBP_LOSSLESS_WIDTH_MASK) shl BYTE_SHIFT)
