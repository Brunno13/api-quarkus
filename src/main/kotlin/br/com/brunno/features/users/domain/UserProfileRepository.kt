package br.com.brunno.features.users.domain

import java.util.UUID

interface UserProfileRepository : UserRepository {
    /** Returns the profile immediately after the atomic rename. Returns null when the user no longer exists. */
    fun updateName(
        id: UUID,
        name: String,
    ): User?

    /** Reserve a unique key before PUT. An abandoned reservation is recovered after expiry. */
    fun reserveAvatar(
        id: UUID,
        key: String,
    ): Boolean

    /** Atomically retire a reservation or confirm a pending deletion, excluding the active key. */
    fun retireAvatar(
        id: UUID,
        key: String,
    ): Boolean

    fun acknowledgeDeletion(
        id: UUID,
        key: String,
    ): Unit

    /**
     * Returns the profile immediately after the conditional swap. Succeeds only when the stored avatar
     * key equals [expectedKey] (null matches a user without an avatar). Passing
     * a null [avatar] clears the reference. Returns null on a missing user or
     * a concurrent modification.
     */
    fun updateAvatar(
        id: UUID,
        expectedKey: String?,
        avatar: UserAvatar?,
    ): User?
}
