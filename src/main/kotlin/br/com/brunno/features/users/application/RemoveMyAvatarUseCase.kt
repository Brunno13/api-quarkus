package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.UserProfileRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/**
 * Clears the avatar reference first, so the old object stops being served
 * even when the storage deletion fails. Idempotent: removing an avatar that
 * is already absent succeeds without touching storage.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class RemoveMyAvatarUseCase(
    private val repository: UserProfileRepository,
    private val storage: AvatarStorage,
) {
    fun execute(userId: UUID) {
        val avatar = ProfileUserLookup.requireUser(repository, userId).avatar ?: return

        if (repository.updateAvatar(userId, avatar.key, null) == null) {
            ProfileUserLookup.resolveFailedSwap(repository, userId)
        }

        AvatarCleanup(repository, storage).deleteRetired(userId, avatar.key)
    }
}
