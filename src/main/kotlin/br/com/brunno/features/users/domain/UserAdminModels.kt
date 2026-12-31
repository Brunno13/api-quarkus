package br.com.brunno.features.users.domain

import java.time.Instant
import java.util.UUID

/** Query filter and pagination parameters for administrative user listing (AQK-32). */
data class UserAdminQuery(
    val page: Int = 0,
    val size: Int = 20,
    val search: String? = null,
    val role: UserRole? = null,
    val enabled: Boolean? = null,
) {
    init {
        require(page >= 0) { "page must be non-negative" }
        require(size in 1..MAX_PAGE_SIZE) { "size must be between 1 and $MAX_PAGE_SIZE" }
        val trimmedSearch = search?.trim()
        val tooLong = trimmedSearch != null && trimmedSearch.length > MAX_SEARCH_LENGTH
        if (tooLong || search?.any(Char::isISOControl) == true) {
            throw UserInvalidAdminRequestException("Invalid search query")
        }
    }

    companion object {
        const val MAX_PAGE_SIZE = 100
        const val MAX_SEARCH_LENGTH = 100
        const val MAX_EMAIL_LENGTH = 254
    }
}

/** Pure domain page envelope returned by [UserAdminRepository]. */
data class UserAdminPage(
    val items: List<User>,
    val totalItems: Long,
)

/** Administrative user queries and mutations kept separate from [UserRepository]. */
interface UserAdminRepository {
    fun findPage(query: UserAdminQuery): UserAdminPage

    fun findByIds(ids: Set<UUID>): Map<UUID, User>

    fun update(
        id: UUID,
        name: String,
        email: String,
        roles: Set<UserRole>,
    ): User?

    fun updateEnabled(
        id: UUID,
        enabled: Boolean,
    ): User?

    fun recordLastLogin(
        id: UUID,
        at: Instant,
    )

    fun countAll(): Long

    fun countActive(): Long

    fun countActiveAdmins(): Long
}

class UserNotFoundException : RuntimeException("User not found")

class UserAdminConflictException(
    val reason: String,
) : RuntimeException(reason) {
    companion object {
        const val CANNOT_MODIFY_SELF = "cannot_modify_self"
        const val LAST_ADMIN_REQUIRED = "last_admin_required"
    }
}

class UserInvalidAdminRequestException(
    message: String,
) : RuntimeException(message)

class UserInvalidPasswordException : RuntimeException("Invalid password")
