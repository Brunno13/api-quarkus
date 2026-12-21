package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class UpdateMyProfileNameUseCase(
    private val repository: UserRepository,
) {
    fun execute(
        userId: UUID,
        rawName: String,
    ): User {
        val name = rawName.trim()
        if (name.isBlank() || name.length > ProfileLimits.MAX_PROFILE_NAME_LENGTH) {
            throw InvalidProfileNameException()
        }

        val current = ProfileUserLookup.requireUser(repository, userId)
        if (!repository.updateName(userId, name)) {
            ProfileUserLookup.resolveFailedSwap(repository, userId)
        }
        return current.copy(name = name)
    }
}
