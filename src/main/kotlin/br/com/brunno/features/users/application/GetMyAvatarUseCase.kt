package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarNotFoundException
import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.StoredAvatar
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/** Serves only the avatar object referenced by the authenticated user's profile. */
@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class GetMyAvatarUseCase(
    private val repository: UserRepository,
    private val storage: AvatarStorage,
) {
    fun execute(userId: UUID): StoredAvatar {
        val avatar = ProfileUserLookup.requireUser(repository, userId).avatar ?: throw ProfileAvatarNotFoundException()

        val stored =
            try {
                storage.get(avatar.key)
            } catch (error: AvatarNotFoundException) {
                throw ProfileAvatarNotFoundException(error)
            }
        return verifyStored(stored, avatar)
    }

    private fun verifyStored(
        stored: StoredAvatar,
        avatar: UserAvatar,
    ): StoredAvatar {
        if (stored.content.size.toLong() != avatar.sizeBytes || stored.contentType != avatar.contentType) {
            throw AvatarStorageException()
        }
        val expected = ValidatedAvatarImage(avatar.contentType, avatar.width, avatar.height)
        if (inspectStored(stored) != expected) throw AvatarStorageException()
        return StoredAvatar(stored.content, avatar.contentType)
    }

    private fun inspectStored(stored: StoredAvatar): ValidatedAvatarImage =
        try {
            AvatarImageInspector.inspect(stored.content)
        } catch (_: InvalidAvatarException) {
            throw AvatarStorageException()
        }
}
