package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminConflictException
import br.com.brunno.features.users.domain.UserAdminPage
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserInvalidAdminRequestException
import br.com.brunno.features.users.domain.UserNotFoundException
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import jakarta.inject.Inject
import java.util.UUID

/** Enriched user record paired with credential presence (never a hash). */
data class AdminUserRecord(
    val user: User,
    val hasCredentials: Boolean,
)

data class AdminUserPageResult(
    val items: List<AdminUserRecord>,
    val page: Int,
    val size: Int,
    val totalItems: Long,
)

@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class UserAdminUseCases internal constructor(
    private val users: UserRepository,
    private val adminUsers: UserAdminRepository,
    private val credentialAdminPort: UserCredentialAdminPort?,
) {
    @Inject
    constructor(
        users: UserRepository,
        adminUsers: UserAdminRepository,
        credentialAdminPortInstance: Instance<UserCredentialAdminPort>,
    ) : this(
        users = users,
        adminUsers = adminUsers,
        credentialAdminPort = if (credentialAdminPortInstance.isResolvable) credentialAdminPortInstance.get() else null,
    )

    fun listPage(query: UserAdminQuery): AdminUserPageResult {
        val page: UserAdminPage = adminUsers.findPage(query)
        val credentialUserIds =
            credentialAdminPort
                ?.hasCredentialsByUserIds(page.items.map { it.id }.toSet())
                .orEmpty()
        return AdminUserPageResult(
            items = page.items.map { user -> AdminUserRecord(user, user.id in credentialUserIds) },
            page = query.page,
            size = query.size,
            totalItems = page.totalItems,
        )
    }

    fun getById(id: UUID): AdminUserRecord = toRecord(requireUser(id))

    fun hasCredentials(id: UUID): Boolean = credentialAdminPort?.hasCredentials(id) ?: false

    fun updateUser(
        id: UUID,
        name: String,
        email: String,
        roles: Set<UserRole>,
        actorId: UUID,
    ): AdminUserRecord {
        val (trimmedName, normalizedEmail) = validateUpdateInput(name, email, roles)
        val current = requireUser(id)
        val removingAdmin = isRemovingAdmin(current, roles)
        val removingActiveAdmin = current.enabled && removingAdmin
        guardAdminSafety(
            targetId = id,
            actorId = actorId,
            forbidSelf = removingAdmin,
            guardsLastAdmin = removingActiveAdmin,
        )

        val updated = adminUsers.update(id, trimmedName, normalizedEmail, roles) ?: throw UserNotFoundException()
        // Concurrent demotion guard for standalone MongoDB deployments without transactions.
        // Evaluate against post-write `updated` so a concurrent re-enable cannot bypass rollback.
        if (removingAdmin && updated.enabled && adminUsers.countActiveAdmins() == 0L) {
            adminUsers.update(id, updated.name, updated.email, current.roles)
            throw UserAdminConflictException(UserAdminConflictException.LAST_ADMIN_REQUIRED)
        }
        if ((current.roles - roles).isNotEmpty()) {
            credentialAdminPort?.revokeAllSessions(id)
        }
        return toRecord(updated)
    }

    fun updateStatus(
        id: UUID,
        enabled: Boolean,
        actorId: UUID,
    ): AdminUserRecord {
        val current = requireUser(id)
        val disabling = !enabled
        val disablingActiveAdmin = disabling && isActiveAdmin(current)
        guardAdminSafety(
            targetId = id,
            actorId = actorId,
            forbidSelf = disabling,
            guardsLastAdmin = disablingActiveAdmin,
        )

        val updated = adminUsers.updateEnabled(id, enabled) ?: throw UserNotFoundException()
        // Concurrent disable guard for standalone MongoDB deployments without transactions.
        // Evaluate against post-write `updated` so a concurrent promotion cannot bypass rollback.
        if (disabling && UserRole.ADMIN in updated.roles && adminUsers.countActiveAdmins() == 0L) {
            adminUsers.updateEnabled(id, true)
            throw UserAdminConflictException(UserAdminConflictException.LAST_ADMIN_REQUIRED)
        }
        if (disabling) {
            credentialAdminPort?.revokeAllSessions(id)
        }
        return toRecord(updated)
    }

    fun resetPassword(
        id: UUID,
        rawPassword: String,
    ) {
        requireUser(id)
        val port = credentialAdminPort ?: error("UserCredentialAdminPort is not available")
        port.validateInitialPassword(rawPassword)
        port.resetPassword(id, rawPassword)
        port.revokeAllSessions(id)
    }

    private fun requireUser(id: UUID): User = users.findById(id) ?: throw UserNotFoundException()

    private fun validateUpdateInput(
        name: String,
        email: String,
        roles: Set<UserRole>,
    ): Pair<String, String> {
        val trimmedName = name.trim()
        val normalizedEmail = UserEmail.normalize(email)
        val invalidEmail =
            normalizedEmail.isBlank() ||
                normalizedEmail.length > UserAdminQuery.MAX_EMAIL_LENGTH ||
                !UserEmail.isValid(normalizedEmail)
        val failure: RuntimeException? =
            when {
                !isValidUserName(trimmedName) -> UserInvalidAdminRequestException("Invalid user name")
                invalidEmail -> InvalidUserEmailFormatException()
                roles.isEmpty() -> UserInvalidAdminRequestException("At least one role is required")
                else -> null
            }
        if (failure != null) throw failure
        return trimmedName to normalizedEmail
    }

    private fun guardAdminSafety(
        targetId: UUID,
        actorId: UUID,
        forbidSelf: Boolean = true,
        guardsLastAdmin: Boolean,
    ) {
        val conflict =
            when {
                forbidSelf && targetId == actorId -> {
                    UserAdminConflictException.CANNOT_MODIFY_SELF
                }

                guardsLastAdmin && adminUsers.countActiveAdmins() <= 1L -> {
                    UserAdminConflictException.LAST_ADMIN_REQUIRED
                }

                else -> {
                    null
                }
            }
        if (conflict != null) throw UserAdminConflictException(conflict)
    }

    private fun toRecord(user: User): AdminUserRecord {
        val hasCreds = credentialAdminPort?.hasCredentials(user.id) ?: false
        return AdminUserRecord(user, hasCreds)
    }
}

private fun isRemovingAdmin(
    current: User,
    nextRoles: Set<UserRole>,
): Boolean = UserRole.ADMIN in current.roles && UserRole.ADMIN !in nextRoles

private fun isActiveAdmin(user: User): Boolean = user.enabled && UserRole.ADMIN in user.roles

internal fun isValidUserName(trimmedName: String): Boolean =
    trimmedName.isNotBlank() &&
        trimmedName.length <= ProfileLimits.MAX_PROFILE_NAME_LENGTH &&
        trimmedName.none(Char::isISOControl)
