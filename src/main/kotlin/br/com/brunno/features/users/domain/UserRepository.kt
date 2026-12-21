package br.com.brunno.features.users.domain

import java.util.UUID

interface UserRepository {
    fun findById(id: UUID): User?

    fun findByEmail(email: String): User?

    fun create(user: User): User

    /** Atomically renames the user. Returns false when the user no longer exists. */
    fun updateName(
        id: UUID,
        name: String,
    ): Boolean = throw UnsupportedOperationException("updateName is not implemented by this repository")

    /** Reserve a unique key before PUT. An abandoned reservation is recovered after expiry. */
    fun reserveAvatar(
        id: UUID,
        key: String,
    ): Boolean = throw UnsupportedOperationException()

    /** Atomically retire a reservation or confirm a pending deletion, excluding the active key. */
    fun retireAvatar(
        id: UUID,
        key: String,
    ): Boolean = throw UnsupportedOperationException()

    fun acknowledgeDeletion(
        id: UUID,
        key: String,
    ): Unit = throw UnsupportedOperationException()

    /**
     * Compare-and-swap avatar replacement. Succeeds only when the stored avatar
     * key equals [expectedKey] (null matches a user without an avatar). Passing
     * a null [avatar] clears the reference. Returns false on a missing user or
     * a concurrent modification.
     */
    fun updateAvatar(
        id: UUID,
        expectedKey: String?,
        avatar: UserAvatar?,
    ): Boolean = throw UnsupportedOperationException("updateAvatar is not implemented by this repository")
}
