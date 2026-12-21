package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarNotFoundException
import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.StoredAvatar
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

        return try {
            storage.get(avatar.key)
        } catch (error: AvatarNotFoundException) {
            throw ProfileAvatarNotFoundException(error)
        }
    }
}
