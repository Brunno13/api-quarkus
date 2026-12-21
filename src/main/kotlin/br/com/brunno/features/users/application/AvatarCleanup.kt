package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.UserRepository
import org.jboss.logging.Logger
import java.util.UUID

class AvatarCleanup(
    private val repository: UserRepository,
    private val storage: AvatarStorage,
) {
    fun deleteRetired(
        id: UUID,
        key: String,
    ) {
        try {
            if (repository.retireAvatar(id, key)) {
                storage.delete(key)
                repository.acknowledgeDeletion(id, key)
            }
        } catch (_: RuntimeException) {
            Logger.getLogger(AvatarCleanup::class.java).warn("Avatar cleanup deferred for retry")
        }
    }
}
