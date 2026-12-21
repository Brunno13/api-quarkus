package br.com.brunno.features.users.domain

import java.time.Instant

/** Metadata of the avatar object stored outside the database. */
data class UserAvatar(
    val key: String,
    val contentType: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val updatedAt: Instant,
) {
    override fun toString(): String =
        "UserAvatar(key=[REDACTED], contentType=$contentType, sizeBytes=$sizeBytes, width=$width, height=$height, updatedAt=$updatedAt)"
}
