package br.com.brunno.support

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminPage
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import io.quarkus.test.junit.QuarkusTestProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import java.time.Instant
import java.util.UUID

class UsersApiTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestUserRepository::class.java,
            TestUserCredentialRepository::class.java,
        )
}

@Alternative
@ApplicationScoped
class TestUserRepository :
    UserRepository,
    UserAdminRepository {
    companion object {
        val EXISTING_USER =
            User(
                id =
                    UUID.fromString(
                        "00000000-0000-0000-0000-000000000001",
                    ),
                name = "API Test User",
                email = "api-test@example.com",
            )
    }

    override fun findById(id: UUID): User? = EXISTING_USER.takeIf { it.id == id }

    override fun findByEmail(email: String): User? = null

    override fun create(user: User): User {
        if (user.email == "existing@example.com") {
            throw UserEmailAlreadyExistsException()
        }

        return user
    }

    override fun findPage(query: UserAdminQuery): UserAdminPage {
        val filtered =
            listOf(EXISTING_USER).filter { user ->
                val matchesSearch =
                    query.search?.trim()?.takeIf { it.isNotEmpty() }?.let { term ->
                        user.name.contains(term, ignoreCase = true) || user.email.contains(term, ignoreCase = true)
                    } ?: true
                val matchesRole = query.role == null || query.role in user.roles
                val matchesEnabled = query.enabled == null || user.enabled == query.enabled
                matchesSearch && matchesRole && matchesEnabled
            }
        val from = query.page.toLong() * query.size.toLong()
        val pageItems =
            if (from >= filtered.size.toLong()) {
                emptyList()
            } else {
                filtered.subList(from.toInt(), minOf(filtered.size, from.toInt() + query.size))
            }
        return UserAdminPage(pageItems, filtered.size.toLong())
    }

    override fun findByIds(ids: Set<UUID>): Map<UUID, User> =
        if (EXISTING_USER.id in ids) mapOf(EXISTING_USER.id to EXISTING_USER) else emptyMap()

    override fun update(
        id: UUID,
        name: String,
        email: String,
        roles: Set<UserRole>,
    ): User? {
        if (id != EXISTING_USER.id) return null
        val normalized = UserEmail.normalize(email)
        if (normalized == "existing@example.com") throw UserEmailAlreadyExistsException()
        return EXISTING_USER.copy(name = name, email = normalized, roles = roles)
    }

    override fun updateEnabled(
        id: UUID,
        enabled: Boolean,
    ): User? = EXISTING_USER.takeIf { it.id == id }?.copy(enabled = enabled)

    override fun recordLastLogin(
        id: UUID,
        at: Instant,
    ) = Unit

    override fun countAll(): Long = 1L

    override fun countActive(): Long = 1L

    override fun countActiveAdmins(): Long = 0L
}
