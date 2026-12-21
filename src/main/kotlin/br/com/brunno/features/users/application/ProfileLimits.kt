package br.com.brunno.features.users.application

object ProfileLimits {
    const val MAX_AVATAR_BYTES: Long = 2L * 1024L * 1024L
    const val MAX_AVATAR_DIMENSION_PIXELS: Int = 4096
    const val MAX_PROFILE_NAME_LENGTH: Int = 100

    val ALLOWED_AVATAR_CONTENT_TYPES: Set<String> =
        setOf("image/png", "image/jpeg", "image/gif", "image/webp")
}
