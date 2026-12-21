package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import org.eclipse.microprofile.config.inject.ConfigProperty
import java.time.Clock
import java.util.UUID

/**
 * Stores a new avatar object before swapping the persisted reference. A
 * failed store leaves the previous avatar intact; a failed swap discards the
 * new object. The previous object is deleted only after the swap succeeds,
 * and only on a best-effort basis: access is already revoked by the metadata
 * change.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class ReplaceMyAvatarUseCase(
    private val repository: UserRepository,
    private val storage: AvatarStorage,
    @ConfigProperty(name = "app.storage.avatars.prefix", defaultValue = "avatars/")
    private val prefix: String,
) {
    fun execute(
        userId: UUID,
        content: ByteArray,
    ): User {
        require(prefix.endsWith("/")) { "Avatar storage prefix must end with /" }

        val inspected = AvatarImageInspector.inspect(content)
        val current = ProfileUserLookup.requireUser(repository, userId)

        val key = prefix + UUID.randomUUID().toString()
        storage.put(key, content, inspected.contentType)

        val avatar =
            UserAvatar(
                key = key,
                contentType = inspected.contentType,
                sizeBytes = content.size.toLong(),
                width = inspected.width,
                height = inspected.height,
                updatedAt = Clock.systemUTC().instant(),
            )

        if (!repository.updateAvatar(userId, current.avatar?.key, avatar)) {
            deleteBestEffort(key)
            ProfileUserLookup.resolveFailedSwap(repository, userId)
        }

        current.avatar?.key?.let { previousKey -> deleteBestEffort(previousKey) }
        return current.copy(avatar = avatar)
    }

    private fun deleteBestEffort(key: String) {
        runCatching { storage.delete(key) }
    }
}
