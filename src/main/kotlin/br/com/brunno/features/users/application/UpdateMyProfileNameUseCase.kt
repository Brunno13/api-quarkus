package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserProfileRepository
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class UpdateMyProfileNameUseCase(
    private val repository: UserProfileRepository,
) {
    fun execute(
        userId: UUID,
        rawName: String,
    ): User {
        val name = rawName.trim()
        if (name.isBlank() || name.length > ProfileLimits.MAX_PROFILE_NAME_LENGTH) {
            throw InvalidProfileNameException()
        }

        return repository.updateName(userId, name) ?: throw ProfileUserNotFoundException()
    }
}
