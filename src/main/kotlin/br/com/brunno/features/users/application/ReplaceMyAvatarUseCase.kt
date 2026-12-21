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

/** A durable reservation survives a process crash or an ambiguous write result. */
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

        storage.requireEnabled()
        val key = prefix + UUID.randomUUID().toString()
        if (!repository.reserveAvatar(userId, key)) throw ProfileConflictException()

        val avatar =
            UserAvatar(
                key = key,
                contentType = inspected.contentType,
                sizeBytes = content.size.toLong(),
                width = inspected.width,
                height = inspected.height,
                updatedAt = Clock.systemUTC().instant(),
            )

        // If PUT or CAS throws, leave the reservation for reconciliation after the
        // upload deadline. A committed swap consumes it atomically.
        storage.put(key, content, inspected.contentType)
        val cleanup = AvatarCleanup(repository, storage)
        if (!repository.updateAvatar(userId, current.avatar?.key, avatar)) {
            cleanup.deleteRetired(userId, key)
            ProfileUserLookup.resolveFailedSwap(repository, userId)
        }

        current.avatar?.key?.let { cleanup.deleteRetired(userId, it) }
        return current.copy(avatar = avatar)
    }
}
