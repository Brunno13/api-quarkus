package br.com.brunno.features.users.application

/** Detected image facts, derived from the actual bytes, never from a claimed type. */
data class ValidatedAvatarImage(
    val contentType: String,
    val width: Int,
    val height: Int,
)

/**
 * Validates avatar bytes by their real content: magic bytes, container
 * structure and declared dimensions. Deliberately avoids ImageIO so the same
 * checks run in JVM and Native images. The declared type and file name sent
 * by the client are ignored.
 */
object AvatarImageInspector {
    fun inspect(content: ByteArray): ValidatedAvatarImage {
        if (content.isEmpty()) fail("empty")
        if (content.size.toLong() > ProfileLimits.MAX_AVATAR_BYTES) fail("exceeds size limit")

        val detected =
            when {
                PngAvatarInspector.matches(content) -> PngAvatarInspector.parse(content)
                JpegAvatarInspector.matches(content) -> JpegAvatarInspector.parse(content)
                GifAvatarInspector.matches(content) -> GifAvatarInspector.parse(content)
                WebPAvatarInspector.matches(content) -> WebPAvatarInspector.parse(content)
                else -> fail("unsupported image format")
            }

        requireDimensionsWithinLimits(detected)
        return detected
    }

    private fun requireDimensionsWithinLimits(image: ValidatedAvatarImage) {
        if (image.width <= 0 || image.height <= 0) fail("invalid dimensions")
        if (image.width > ProfileLimits.MAX_AVATAR_DIMENSION_PIXELS ||
            image.height > ProfileLimits.MAX_AVATAR_DIMENSION_PIXELS
        ) {
            fail("exceeds dimension limit")
        }
    }

    private fun fail(reason: String): Nothing = throw InvalidAvatarException(reason)
}
