package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserInvalidAdminRequestException
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import jakarta.inject.Inject
import java.time.Clock
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class CreateUserUseCase internal constructor(
    private val repository: UserRepository,
    private val credentialAdminPort: UserCredentialAdminPort?,
    private val clock: Clock,
) {
    @Inject
    constructor(
        repository: UserRepository,
        credentialAdminPortInstance: Instance<UserCredentialAdminPort>,
    ) : this(
        repository = repository,
        credentialAdminPort = if (credentialAdminPortInstance.isResolvable) credentialAdminPortInstance.get() else null,
        clock = Clock.systemUTC(),
    )

    constructor(repository: UserRepository) : this(repository, null, Clock.systemUTC())

    fun execute(command: CreateUserCommand): User {
        val name = command.name.trim()
        val email = UserEmail.normalize(command.email)

        require(name.isNotBlank()) { "User name must not be blank" }
        require(email.isNotBlank()) { "User email must not be blank" }
        val roles = command.roles ?: setOf(UserRole.USER)
        validateCreateInputs(name, email, roles)

        val rawPassword = command.initialPassword
        if (rawPassword != null) {
            val port = requireCredentialPort()
            // Validate strictly BEFORE persisting the user to avoid partial creation on weak passwords.
            port.validateInitialPassword(rawPassword)
        }

        val user =
            User(
                id = UUID.randomUUID(),
                name = name,
                email = email,
                roles = roles,
                enabled = true,
                createdAt = clock.instant(),
                lastLoginAt = null,
            )

        val created = repository.create(user)
        if (rawPassword != null) {
            requireCredentialPort().provisionInitialPassword(created.id, rawPassword)
        }
        return created
    }

    private fun requireCredentialPort(): UserCredentialAdminPort {
        val port = credentialAdminPort
        return port ?: error("UserCredentialAdminPort is not available")
    }
}

private fun validateCreateInputs(
    name: String,
    email: String,
    roles: Set<UserRole>,
) {
    val invalidEmail = email.length > UserAdminQuery.MAX_EMAIL_LENGTH || !UserEmail.isValid(email)
    val failure: RuntimeException? =
        when {
            !isValidUserName(name) -> UserInvalidAdminRequestException("Invalid user name")
            invalidEmail -> InvalidUserEmailFormatException()
            roles.isEmpty() -> UserInvalidAdminRequestException("At least one role is required")
            else -> null
        }
    if (failure != null) throw failure
}
