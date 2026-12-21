package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import java.util.UUID

/** Shared existence and compare-and-swap failure handling for profile use cases. */
internal object ProfileUserLookup {
    fun requireUser(
        repository: UserRepository,
        userId: UUID,
    ): User = repository.findById(userId) ?: throw ProfileUserNotFoundException()

    /** Distinguishes a vanished user from a concurrent modification after a failed swap. */
    fun resolveFailedSwap(
        repository: UserRepository,
        userId: UUID,
    ): Nothing {
        if (repository.findById(userId) == null) throw ProfileUserNotFoundException()
        throw ProfileConflictException()
    }
}
