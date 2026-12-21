package br.com.brunno.features.users.application

internal object GifAvatarInspector {
    private const val HEADER_SIZE = 13
    private const val WIDTH_OFFSET = 6
    private const val HEIGHT_OFFSET = 8

    fun matches(content: ByteArray): Boolean =
        content.size >= HEADER_SIZE &&
            (content.startsWithAscii("GIF87a") || content.startsWithAscii("GIF89a"))

    fun parse(content: ByteArray): ValidatedAvatarImage =
        ValidatedAvatarImage(
            contentType = "image/gif",
            width = content.littleEndianShort(WIDTH_OFFSET),
            height = content.littleEndianShort(HEIGHT_OFFSET),
        )
}
