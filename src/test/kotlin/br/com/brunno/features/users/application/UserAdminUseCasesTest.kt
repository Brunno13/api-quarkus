package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminConflictException
import br.com.brunno.features.users.domain.UserAdminPage
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserInvalidAdminRequestException
import br.com.brunno.features.users.domain.UserInvalidPasswordException
import br.com.brunno.features.users.domain.UserNotFoundException
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import br.com.brunno.features.users.infrastructure.DefaultSystemUserStatsProvider
import br.com.brunno.features.users.infrastructure.DefaultUserLoginTracker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class UserAdminUseCasesTest {
    private val now = Instant.parse("2026-12-31T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    private class FakeUserStore :
        UserRepository,
        UserAdminRepository {
        val users = linkedMapOf<UUID, User>()
        var lastLoginRecorded: Pair<UUID, Instant>? = null

        override fun findById(id: UUID): User? = users[id]

        override fun findByEmail(email: String): User? = users.values.firstOrNull { it.email == email }

        override fun create(user: User): User = user.also { users[it.id] = it }

        override fun findPage(query: UserAdminQuery): UserAdminPage {
            val filtered =
                users.values.filter { u ->
                    (query.role == null || query.role in u.roles) &&
                        (query.enabled == null || u.enabled == query.enabled)
                }
            return UserAdminPage(filtered, filtered.size.toLong())
        }

        override fun findByIds(ids: Set<UUID>): Map<UUID, User> {
            val found = mutableMapOf<UUID, User>()
            for (id in ids) {
                users[id]?.let { found[id] = it }
            }
            return found
        }

        override fun update(
            id: UUID,
            name: String,
            email: String,
            roles: Set<UserRole>,
        ): User? =
            users[id]?.copy(name = name, email = email, roles = roles)?.also {
                users[id] = it
            }

        override fun updateEnabled(
            id: UUID,
            enabled: Boolean,
        ): User? = users[id]?.copy(enabled = enabled)?.also { users[id] = it }

        override fun recordLastLogin(
            id: UUID,
            at: Instant,
        ) {
            lastLoginRecorded = id to at
            users[id]?.let { users[id] = it.copy(lastLoginAt = at) }
        }

        override fun countAll(): Long = users.size.toLong()

        override fun countActive(): Long = users.values.count { it.enabled }.toLong()

        override fun countActiveAdmins(): Long {
            val admins = users.values.filter { it.enabled && UserRole.ADMIN in it.roles }
            return admins.size.toLong()
        }
    }

    private class FakeCredentialPort : UserCredentialAdminPort {
        val withCredentials = mutableSetOf<UUID>()
        val provisioned = mutableListOf<UUID>()
        val reset = mutableListOf<UUID>()
        val revoked = mutableListOf<UUID>()

        override fun hasCredentials(userId: UUID): Boolean = userId in withCredentials

        override fun hasCredentialsByUserIds(userIds: Set<UUID>): Set<UUID> {
            val matches = mutableSetOf<UUID>()
            for (id in userIds) {
                if (id in withCredentials) matches += id
            }
            return matches
        }

        override fun validateInitialPassword(rawPassword: String) {
            if (rawPassword.length < 15) throw UserInvalidPasswordException()
        }

        override fun provisionInitialPassword(
            userId: UUID,
            rawPassword: String,
        ) {
            withCredentials += userId
            provisioned += userId
        }

        override fun resetPassword(
            userId: UUID,
            rawPassword: String,
        ) {
            withCredentials += userId
            reset += userId
        }

        override fun revokeAllSessions(userId: UUID) {
            revoked += userId
        }
    }

    @Test
    fun `create user validates initialPassword before persist and assigns optional roles`() {
        val store = FakeUserStore()
        val port = FakeCredentialPort()
        val useCase = CreateUserUseCase(store, port, clock)

        assertThrows(UserInvalidPasswordException::class.java) {
            useCase.execute(
                CreateUserCommand(
                    name = "Weak User",
                    email = "weak@example.test",
                    roles = setOf(UserRole.USER),
                    initialPassword = "test-short",
                ),
            )
        }
        assertTrue(store.users.isEmpty())

        assertThrows(UserInvalidAdminRequestException::class.java) {
            useCase.execute(CreateUserCommand("Empty Role", "empty@example.test", roles = emptySet()))
        }

        val created =
            useCase.execute(
                CreateUserCommand(
                    name = "Admin One",
                    email = "ADMIN1@EXAMPLE.TEST",
                    roles = setOf(UserRole.ADMIN),
                    initialPassword = "test-valid-admin-pass-1",
                ),
            )
        assertEquals("admin1@example.test", created.email)
        assertEquals(setOf(UserRole.ADMIN), created.roles)
        assertEquals(now, created.createdAt)
        assertEquals(listOf(created.id), port.provisioned)
        assertTrue(port.hasCredentials(created.id))
    }

    @Test
    fun `updateUser enforces validation, self-demotion, last active admin and concurrent rollback`() {
        val store = FakeUserStore()
        val port = FakeCredentialPort()
        val useCases = UserAdminUseCases(store, store, port)
        val admin1 = User(UUID.randomUUID(), "Admin 1", "a1@example.test", setOf(UserRole.ADMIN), enabled = true)
        val admin2 = User(UUID.randomUUID(), "Admin 2", "a2@example.test", setOf(UserRole.ADMIN), enabled = true)
        store.users[admin1.id] = admin1
        store.users[admin2.id] = admin2

        assertThrows(UserNotFoundException::class.java) {
            useCases.updateUser(UUID.randomUUID(), "X", "x@example.test", setOf(UserRole.USER), admin1.id)
        }
        assertThrows(UserInvalidAdminRequestException::class.java) {
            useCases.updateUser(admin2.id, "   ", "a2@example.test", setOf(UserRole.USER), admin1.id)
        }
        assertThrows(InvalidUserEmailFormatException::class.java) {
            useCases.updateUser(admin2.id, "Admin 2", "bad-email", setOf(UserRole.USER), admin1.id)
        }
        assertThrows(UserInvalidAdminRequestException::class.java) {
            useCases.updateUser(admin2.id, "Admin 2", "a2@example.test", emptySet(), admin1.id)
        }

        val selfErr =
            assertThrows(UserAdminConflictException::class.java) {
                useCases.updateUser(admin1.id, "Admin 1", "a1@example.test", setOf(UserRole.USER), admin1.id)
            }
        assertEquals(UserAdminConflictException.CANNOT_MODIFY_SELF, selfErr.reason)

        // With 2 active admins, demoting admin2 succeeds and revokes active sessions (C1).
        val demoted = useCases.updateUser(admin2.id, "User 2", "u2@example.test", setOf(UserRole.USER), admin1.id)
        assertEquals(setOf(UserRole.USER), demoted.user.roles)
        assertEquals(listOf(admin2.id), port.revoked)

        // Restore admin2 and simulate concurrent removal dropping active admins to 0 while email also changed (M3).
        store.users[admin2.id] = admin2
        val fakeZero =
            object : UserAdminRepository by store {
                private var calls = 0

                override fun countActiveAdmins(): Long {
                    calls += 1
                    return if (calls == 1) 2L else 0L
                }
            }
        val raceUseCases = UserAdminUseCases(store, fakeZero, port)
        val raceErr =
            assertThrows(UserAdminConflictException::class.java) {
                raceUseCases.updateUser(admin2.id, "User 2", "new-email@example.test", setOf(UserRole.USER), admin1.id)
            }
        assertEquals(UserAdminConflictException.LAST_ADMIN_REQUIRED, raceErr.reason)
        assertEquals(setOf(UserRole.ADMIN), store.users[admin2.id]?.roles)
        assertEquals("new-email@example.test", store.users[admin2.id]?.email)

        // Reject oversized name and control characters (M2).
        assertThrows(UserInvalidAdminRequestException::class.java) {
            useCases.updateUser(admin2.id, "a".repeat(101), "a2@example.test", setOf(UserRole.USER), admin1.id)
        }
        assertThrows(UserInvalidAdminRequestException::class.java) {
            useCases.updateUser(admin2.id, "Bad\u0000Name", "a2@example.test", setOf(UserRole.USER), admin1.id)
        }

        // Single remaining active admin cannot be demoted even by another actor.
        store.users.remove(admin2.id)
        val lastErr =
            assertThrows(UserAdminConflictException::class.java) {
                useCases.updateUser(admin1.id, "Admin 1", "a1@example.test", setOf(UserRole.USER), UUID.randomUUID())
            }
        assertEquals(UserAdminConflictException.LAST_ADMIN_REQUIRED, lastErr.reason)
    }

    @Test
    fun `updateStatus concurrent disable rollback, getById and no-port fallbacks work`() {
        val store = FakeUserStore()
        val admin1 = User(UUID.randomUUID(), "Admin 1", "a1@example.test", setOf(UserRole.ADMIN), enabled = true)
        val admin2 = User(UUID.randomUUID(), "Admin 2", "a2@example.test", setOf(UserRole.ADMIN), enabled = true)
        store.users[admin1.id] = admin1
        store.users[admin2.id] = admin2

        val raceRepo =
            object : UserAdminRepository by store {
                private var calls = 0

                override fun countActiveAdmins(): Long {
                    calls += 1
                    return if (calls == 1) 2L else 0L
                }
            }
        val useCases = UserAdminUseCases(store, raceRepo, null)
        assertThrows(UserAdminConflictException::class.java) {
            useCases.updateStatus(admin2.id, false, admin1.id)
        }
        assertTrue(store.users[admin2.id]?.enabled == true)
        assertFalse(useCases.hasCredentials(admin1.id))
        assertEquals(admin1.id, useCases.getById(admin1.id).user.id)
        assertThrows(UserNotFoundException::class.java) { useCases.getById(UUID.randomUUID()) }
        assertThrows(UserInvalidAdminRequestException::class.java) {
            UserAdminQuery(search = "bad\u0000term")
        }
        assertThrows(UserInvalidAdminRequestException::class.java) {
            UserAdminQuery(search = "a".repeat(101))
        }
        assertFalse(
            br.com.brunno.features.users.domain.UserEmail
                .isValid("a\u0000b@example.test"),
        )
        assertFalse(
            br.com.brunno.features.users.domain.UserEmail
                .isValid("a\u001Bb@example.test"),
        )
        val cmd = CreateUserCommand("Secret", "secret@example.test", initialPassword = "test-secret-password-1")
        assertFalse(cmd.toString().contains("test-secret-password-1"))
        assertFalse(cmd.toString().contains("secret@example.test"))
    }

    @Test
    fun `updateStatus, resetPassword, listPage, tracker and stats work properly`() {
        val store = FakeUserStore()
        val port = FakeCredentialPort()
        val useCases = UserAdminUseCases(store, store, port)
        val admin = User(UUID.randomUUID(), "Admin", "admin@example.test", setOf(UserRole.ADMIN), enabled = true)
        val user = User(UUID.randomUUID(), "User", "user@example.test", setOf(UserRole.USER), enabled = true)
        store.users[admin.id] = admin
        store.users[user.id] = user
        port.withCredentials += user.id

        val page = useCases.listPage(UserAdminQuery(page = 0, size = 20))
        assertEquals(2L, page.totalItems)
        assertFalse(page.items.first { it.user.id == admin.id }.hasCredentials)
        assertTrue(page.items.first { it.user.id == user.id }.hasCredentials)

        assertThrows(UserAdminConflictException::class.java) {
            useCases.updateStatus(admin.id, false, admin.id)
        }
        assertThrows(UserAdminConflictException::class.java) {
            useCases.updateStatus(admin.id, false, UUID.randomUUID())
        }

        val disabled = useCases.updateStatus(user.id, false, admin.id)
        assertFalse(disabled.user.enabled)
        assertEquals(listOf(user.id), port.revoked)

        val reenabled = useCases.updateStatus(user.id, true, admin.id)
        assertTrue(reenabled.user.enabled)
        assertEquals(1, port.revoked.size)

        assertThrows(UserNotFoundException::class.java) {
            useCases.resetPassword(UUID.randomUUID(), "test-valid-reset-pass-1")
        }
        assertThrows(UserInvalidPasswordException::class.java) {
            useCases.resetPassword(user.id, "test-short")
        }
        useCases.resetPassword(user.id, "test-valid-reset-pass-1")
        assertEquals(listOf(user.id), port.reset)
        assertEquals(2, port.revoked.size)

        DefaultUserLoginTracker(store).recordLastLogin(user.id, now)
        assertEquals(now, store.users[user.id]?.lastLoginAt)

        val stats = DefaultSystemUserStatsProvider(store).read()
        assertEquals(2L, stats.totalUsers)
        assertEquals(2L, stats.activeUsers)
        assertEquals(1L, stats.activeAdminCount)
    }
}
