package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.UserProfileRepository
import org.jboss.logging.Logger
import java.util.UUID

class AvatarCleanup(
    private val repository: UserProfileRepository,
    private val storage: AvatarStorage,
) {
    var completed = 0
        private set
    var deferred = 0
        private set

    fun deleteRetired(
        id: UUID,
        key: String,
    ) {
        try {
            if (repository.retireAvatar(id, key)) {
                storage.delete(key)
                repository.acknowledgeDeletion(id, key)
                completed++
            }
        } catch (_: RuntimeException) {
            deferred++
            Logger.getLogger(AvatarCleanup::class.java).warn("Avatar cleanup deferred for retry")
        }
    }
}
