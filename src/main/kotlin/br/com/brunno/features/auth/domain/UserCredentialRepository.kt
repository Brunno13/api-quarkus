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
}
