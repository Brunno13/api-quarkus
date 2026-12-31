package br.com.brunno.features.auth.domain

import java.util.UUID

interface UserCredentialRepository {
    fun findByUserId(userId: UUID): UserCredential?

    fun create(credential: UserCredential): UserCredential

    /** Replaces an existing credential hash. Returns false when no credential exists for [userId]. */
    fun updatePasswordHash(
        userId: UUID,
        newPasswordHash: String,
    ): Boolean

    /** Batch check for credential presence (never returns hashes). */
    fun findExistingUserIds(userIds: Set<UUID>): Set<UUID> {
        val existing = mutableSetOf<UUID>()
        for (id in userIds) {
            if (findByUserId(id) != null) existing += id
        }
        return existing
    }

    /** Creates or replaces the credential hash for [userId]. */
    fun upsertPasswordHash(
        userId: UUID,
        newPasswordHash: String,
    ) {
        if (!updatePasswordHash(userId, newPasswordHash)) {
            create(UserCredential(userId = userId, passwordHash = newPasswordHash))
        }
    }
}
