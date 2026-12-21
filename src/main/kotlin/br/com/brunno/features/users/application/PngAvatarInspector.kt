package br.com.brunno.features.users.application

internal object PngAvatarInspector {
    private val SIGNATURE = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private const val IHDR_OFFSET = 12
    private const val WIDTH_OFFSET = 16
    private const val HEIGHT_OFFSET = 20
    private const val IHDR_END_OFFSET = 24

    fun matches(content: ByteArray): Boolean =
        content.size >= SIGNATURE.size &&
            SIGNATURE.indices.all { content[it] == SIGNATURE[it] }

    fun parse(content: ByteArray): ValidatedAvatarImage {
        if (content.size < IHDR_END_OFFSET || !content.startsWithAscii("IHDR", IHDR_OFFSET)) {
            fail("malformed PNG header")
        }
        return ValidatedAvatarImage(
            contentType = "image/png",
            width = content.bigEndianInt(WIDTH_OFFSET),
            height = content.bigEndianInt(HEIGHT_OFFSET),
        )
    }

    private fun fail(reason: String): Nothing = throw InvalidAvatarException(reason)
}
