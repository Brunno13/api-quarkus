package br.com.brunno.features.users.domain

/** Bytes of an avatar object, as returned by [AvatarStorage]. */
class StoredAvatar(
    val content: ByteArray,
    val contentType: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoredAvatar) return false
        return contentType == other.contentType && content.contentEquals(other.content)
    }

    override fun hashCode(): Int = 31 * content.contentHashCode() + contentType.hashCode()

    override fun toString(): String = "StoredAvatar(content=[REDACTED], contentType=$contentType)"
}

/** Thrown when the stored avatar object does not exist. */
class AvatarNotFoundException : RuntimeException("Avatar object not found")

/** Thrown when avatar storage is disabled or not configured. */
class AvatarStorageUnavailableException : RuntimeException("Avatar storage is unavailable")

/** Thrown when an avatar storage operation fails. The cause is never exposed to clients. */
class AvatarStorageException(
    cause: Throwable? = null,
) : RuntimeException("Avatar storage operation failed", cause)

/**
 * Port for avatar object storage. Implementations keep objects outside the
 * database and never expose credentials or public URLs to clients.
 */
interface AvatarStorage {
    /** Fail before reserving a key when storage is disabled. */
    fun requireEnabled() = Unit

    fun put(
        key: String,
        content: ByteArray,
        contentType: String,
    )

    fun get(key: String): StoredAvatar

    fun delete(key: String)
}
