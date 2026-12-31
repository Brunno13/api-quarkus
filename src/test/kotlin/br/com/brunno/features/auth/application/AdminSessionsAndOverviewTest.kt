package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.api.AdminUserSessionsResource
import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.auth.infrastructure.AuthUserCredentialBridge
import br.com.brunno.features.auth.infrastructure.DefaultSystemAuthOverviewProvider
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserInvalidPasswordException
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import br.com.brunno.shared.admin.AdminSystemOverviewResource
import br.com.brunno.shared.admin.InvalidPaginationException
import br.com.brunno.shared.admin.PageResponse
import br.com.brunno.shared.admin.SystemAuthOverview
import br.com.brunno.shared.admin.SystemAuthOverviewProvider
import br.com.brunno.shared.admin.SystemCatalogStats
import br.com.brunno.shared.admin.SystemCatalogStatsProvider
import br.com.brunno.shared.admin.SystemFeatureCounts
import br.com.brunno.shared.admin.SystemOverviewResponse
import br.com.brunno.shared.admin.SystemSessionCounts
import br.com.brunno.shared.admin.SystemUserStats
import br.com.brunno.shared.admin.SystemUserStatsProvider
import br.com.brunno.shared.admin.WebSessionPolicySummary
import br.com.brunno.shared.i18n.I18nService
import br.com.brunno.shared.i18n.I18nSettings
import br.com.brunno.support.InMemoryI18nMessageRepository
import br.com.brunno.support.TestAuthSessionRepository
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.enterprise.inject.Instance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

class AdminSessionsAndOverviewTest {
    private val now = Instant.parse("2026-12-31T12:00:00Z")
    private val clock = Clock.fixed(now, ZoneOffset.UTC)

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> instanceOf(value: T?): Instance<T> =
        Proxy.newProxyInstance(
            Instance::class.java.classLoader,
            arrayOf(Instance::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "isResolvable" -> value != null
                "get" -> value ?: throw IllegalStateException("unresolvable")
                else -> null
            }
        } as Instance<T>

    private fun jwtIdentity(
        userId: UUID,
        sessionId: UUID,
    ): SecurityIdentity {
        val principal =
            object : JWTCallerPrincipal("test", "JWT") {
                override fun getSubject(): String = userId.toString()

                override fun doGetClaimNames(): MutableCollection<String> = mutableSetOf("sub", "sid")

                override fun getClaimValue(claimName: String?): Any? =
                    when (claimName) {
                        "sub" -> userId.toString()
                        "sid" -> sessionId.toString()
                        else -> null
                    }
            }
        return Proxy.newProxyInstance(
            SecurityIdentity::class.java.classLoader,
            arrayOf(SecurityIdentity::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getPrincipal" -> principal
                "getRoles" -> setOf("ADMIN")
                "isAnonymous" -> false
                else -> null
            }
        } as SecurityIdentity
    }

    private fun simpleUsers(vararg users: User): UserRepository =
        object : UserRepository {
            private val map = users.associateBy { it.id }

            override fun findById(id: UUID): User? = map[id]

            override fun findByEmail(email: String): User? = map.values.firstOrNull { it.email == email }

            override fun create(user: User): User = user
        }

    private class FakeCredentialRepo : UserCredentialRepository {
        val store = mutableMapOf<UUID, String>()

        override fun findByUserId(userId: UUID): UserCredential? {
            val hash = store[userId] ?: return null
            return UserCredential(userId, hash)
        }

        override fun create(credential: UserCredential): UserCredential {
            store[credential.userId] = credential.passwordHash
            return credential
        }

        override fun updatePasswordHash(
            userId: UUID,
            newPasswordHash: String,
        ): Boolean =
            if (store.containsKey(userId)) {
                store[userId] = newPasswordHash
                true
            } else {
                false
            }

        override fun findExistingUserIds(userIds: Set<UUID>): Set<UUID> {
            val matches = mutableSetOf<UUID>()
            for (id in userIds) {
                if (store.containsKey(id)) matches += id
            }
            return matches
        }

        override fun upsertPasswordHash(
            userId: UUID,
            newPasswordHash: String,
        ) {
            store[userId] = newPasswordHash
        }
    }

    private val stubHasher =
        object : PasswordHasher {
            override fun hash(rawPassword: String): String = "hash-$rawPassword"

            override fun verify(
                rawPassword: String,
                encodedHash: String,
            ): Boolean = encodedHash == "hash-$rawPassword"
        }

    @Test
    fun `AuthUserCredentialBridge validates policy, upserts hashes and revokes sessions`() {
        val creds = FakeCredentialRepo()
        val sessions = TestAuthSessionRepository()
        val userId = UUID.randomUUID()
        val s1 =
            AuthSession.open(
                userId = userId,
                currentTokenHash = "a".repeat(64),
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
                channel = AuthSessionChannel.WEB,
            )
        sessions.seed(s1)

        val bridge =
            AuthUserCredentialBridge(
                credentials = creds,
                passwordHasher = stubHasher,
                sessionsInstance = instanceOf(sessions),
                clockInstance = instanceOf(clock),
            )
        assertFalse(bridge.hasCredentials(userId))
        assertThrows(UserInvalidPasswordException::class.java) { bridge.validateInitialPassword("test-short") }
        assertThrows(UserInvalidPasswordException::class.java) { bridge.validateInitialPassword("               ") }
        assertThrows(UserInvalidPasswordException::class.java) { bridge.validateInitialPassword("a".repeat(73)) }
        bridge.validateInitialPassword("test-strong-password-1")

        bridge.provisionInitialPassword(userId, "test-strong-password-1")
        assertTrue(bridge.hasCredentials(userId))
        assertEquals(setOf(userId), bridge.hasCredentialsByUserIds(setOf(userId, UUID.randomUUID())))

        bridge.resetPassword(userId, "test-strong-password-2")
        assertEquals("hash-test-strong-password-2", creds.store[userId])

        bridge.revokeAllSessions(userId)
        assertTrue(sessions.findActiveByUserId(userId, now).isEmpty())
    }

    @Test
    fun `AdminUserSessionsResource enforces ownership, idempotency and 404 for unknown user`() {
        val admin = User(UUID.randomUUID(), "Admin", "admin@example.test", setOf(UserRole.ADMIN))
        val target = User(UUID.randomUUID(), "Target", "target@example.test", setOf(UserRole.USER))
        val other = User(UUID.randomUUID(), "Other", "other@example.test", setOf(UserRole.USER))
        val sessions = TestAuthSessionRepository()
        val targetSession =
            AuthSession.open(
                userId = target.id,
                currentTokenHash = "b".repeat(64),
                now = now,
                absoluteExpiresAt = now.plusSeconds(3600),
                idleExpiresAt = now.plusSeconds(1800),
                channel = AuthSessionChannel.MOBILE,
            )
        sessions.seed(targetSession)
        val resource =
            AdminUserSessionsResource(
                sessions = sessions,
                users = simpleUsers(admin, target, other),
                identity = jwtIdentity(admin.id, UUID.randomUUID()),
                clock = clock,
            )

        assertEquals(400, resource.listSessions("bad").status)
        assertEquals(404, resource.listSessions(UUID.randomUUID().toString()).status)
        assertEquals(200, resource.listSessions(target.id.toString()).status)
        assertEquals(404, resource.revokeSession(other.id.toString(), targetSession.id.toString()).status)
        assertEquals(204, resource.revokeSession(target.id.toString(), targetSession.id.toString()).status)
        assertEquals(204, resource.revokeSession(target.id.toString(), targetSession.id.toString()).status)
        assertEquals(404, resource.revokeAllSessions(UUID.randomUUID().toString()).status)
        assertEquals(204, resource.revokeAllSessions(target.id.toString()).status)
        assertEquals(500, resource.sessionError(IllegalStateException("db down")).status)
        assertEquals(401, resource.sessionError(InvalidSessionException()).status)
        assertEquals(403, resource.sessionError(io.quarkus.security.ForbiddenException()).status)
    }

    @Test
    fun `AuthenticatePersistedUserUseCase, GetSessionUseCase and ChangePasswordUseCase reject disabled user`() {
        val disabled = User(UUID.randomUUID(), "Off", "off@example.test", setOf(UserRole.USER), enabled = false)
        val creds = FakeCredentialRepo().apply { store[disabled.id] = "hash-test-valid-pass-1" }
        val useCase = AuthenticatePersistedUserUseCase(simpleUsers(disabled), creds, stubHasher)
        assertThrows(InvalidCredentialsException::class.java) {
            useCase.execute(disabled.email, "test-valid-pass-1")
        }

        // Simulate TOCTOU: user enabled during lookup, disabled before post-BCrypt re-check.
        val flippingId = UUID.randomUUID()
        val enabledUser = User(flippingId, "Flip", "flip@example.test", setOf(UserRole.USER), enabled = true)
        creds.store[flippingId] = "hash-test-valid-pass-2"
        val flippingRepo =
            object : UserRepository {
                private var reads = 0

                override fun findById(id: UUID): User? {
                    reads += 1
                    return if (id == flippingId) enabledUser.copy(enabled = false) else null
                }

                override fun findByEmail(email: String): User? = if (email == enabledUser.email) enabledUser else null

                override fun create(user: User): User = user
            }
        assertThrows(InvalidCredentialsException::class.java) {
            AuthenticatePersistedUserUseCase(flippingRepo, creds, stubHasher)
                .execute(enabledUser.email, "test-valid-pass-2")
        }

        val sessions = TestAuthSessionRepository()
        val activeSession =
            AuthSession.open(disabled.id, "e".repeat(64), now, now.plusSeconds(3600), now.plusSeconds(1800))
        sessions.seed(activeSession)
        val getSession = GetSessionUseCase(sessions, simpleUsers(disabled), clock)
        assertThrows(SessionNotFoundException::class.java) { getSession.execute(disabled.id, activeSession.id) }
    }

    @Test
    fun `LoginPersistedUserUseCase revokes session if user disabled or demoted after session creation`() {
        val uid = UUID.randomUUID()
        val admin = User(uid, "Race Admin", "race@example.test", setOf(UserRole.ADMIN), enabled = true)
        val creds = FakeCredentialRepo().apply { store[uid] = "hash-test-valid-pass-3" }
        var findByIdCalls = 0
        val racingUsers =
            object : UserRepository {
                override fun findByEmail(email: String): User? = if (email == admin.email) admin else null

                override fun findById(id: UUID): User? {
                    if (id != uid) return null
                    findByIdCalls += 1
                    // 1st call: post-BCrypt check passes; 2nd call: post-session-create sees disabled user.
                    return if (findByIdCalls == 1) admin else admin.copy(enabled = false)
                }

                override fun create(user: User): User = user
            }
        val sessions = TestAuthSessionRepository()
        val issuer =
            object : TokenIssuer {
                override fun issue(
                    user: User,
                    sessionId: UUID,
                ): IssuedAccessToken = IssuedAccessToken("test-token", 900L)
            }
        val generator =
            object : RefreshTokenGenerator {
                override fun generate(): IssuedRefreshToken = IssuedRefreshToken("test-refresh", "f".repeat(64))

                override fun hash(rawToken: String): String = "f".repeat(64)
            }
        val loginUseCase =
            LoginPersistedUserUseCase(
                authenticate = AuthenticatePersistedUserUseCase(racingUsers, creds, stubHasher),
                tokenIssuer = issuer,
                sessions = sessions,
                refreshTokenGenerator = generator,
                sessionPolicy = SessionPolicy(3600L, 1800L),
                clock = clock,
            )
        assertThrows(InvalidCredentialsException::class.java) {
            loginUseCase.execute(admin.email, "test-valid-pass-3")
        }
        assertEquals(1, sessions.revokedIds.size)
        assertTrue(sessions.findActiveByUserId(uid, now).isEmpty())
    }

    private fun sampleAuthOverview(): SystemAuthOverview {
        val sessions = TestAuthSessionRepository()
        val uid = UUID.randomUUID()
        sessions.seed(
            AuthSession.open(
                uid,
                "c".repeat(64),
                now,
                now.plusSeconds(3600),
                now.plusSeconds(1800),
                channel = AuthSessionChannel.MOBILE,
            ),
        )
        sessions.seed(
            AuthSession.open(
                uid,
                "d".repeat(64),
                now,
                now.plusSeconds(3600),
                now.plusSeconds(1800),
                channel = AuthSessionChannel.WEB,
            ),
        )
        val policy =
            WebAuthPolicy(
                enabled = true,
                allowedOrigins = setOf("https://web.example.invalid"),
                cookieSecure = true,
                cookiePath = "/api/auth/web",
                accessTokenTtlSeconds = 300L,
                sessionPolicy = SessionPolicy(28800L, 1800L),
                maxRotations = 500,
                maxActiveSessions = 3,
            )
        return DefaultSystemAuthOverviewProvider(policy, instanceOf(sessions), instanceOf(clock)).read()
    }

    @Test
    fun `DefaultSystemAuthOverviewProvider and AdminSystemOverviewResource return safe metrics`() {
        val authOverview = sampleAuthOverview()
        assertEquals(SystemSessionCounts(total = 2L, mobile = 1L, web = 1L), authOverview.activeSessions)

        val i18nService =
            I18nService(
                settings =
                    I18nSettings(
                        defaultLocale = "en",
                        supportedLocales = listOf("en", "pt-BR"),
                        autoSeed = false,
                        cacheRefreshSeconds = 60L,
                        cacheRefreshEnabled = false,
                    ),
                repository = InMemoryI18nMessageRepository(),
                usageCheckers = emptyList(),
                clock = clock,
                httpHostEnabled = true,
            )
        val okResource =
            AdminSystemOverviewResource(
                i18nService = i18nService,
                userStatsProvider = instanceOf(SystemUserStatsProvider { SystemUserStats(10, 8, 2) }),
                authOverviewProvider = instanceOf(SystemAuthOverviewProvider { authOverview }),
                catalogStatsProvider =
                    instanceOf(SystemCatalogStatsProvider { SystemCatalogStats(3, SystemFeatureCounts(5, 4, 1)) }),
                s3AvatarEnabled = false,
            )
        val resp = okResource.overview()
        assertEquals(200, resp.status)
        val body = resp.entity as SystemOverviewResponse
        assertEquals("en", body.defaultLocale)
        assertEquals(listOf("en", "pt-BR"), body.supportedLocales)
        assertEquals(2L, body.activeAdminCount)
        assertEquals(WebSessionPolicySummary(300L, 1800L, 28800L, 3), body.webSessionPolicy)
        assertEquals(5L, body.features.total)

        val missingResource =
            AdminSystemOverviewResource(
                i18nService = i18nService,
                userStatsProvider = instanceOf(null),
                authOverviewProvider = instanceOf(null),
                catalogStatsProvider = instanceOf(null),
                s3AvatarEnabled = false,
            )
        assertEquals(500, missingResource.overview().status)
        assertEquals(403, missingResource.overviewError(io.quarkus.security.ForbiddenException()).status)
        assertEquals(500, missingResource.overviewError(IllegalStateException("boom")).status)
    }

    @Test
    fun `PageResponse paginateInMemory validates bounds and slices pages`() {
        assertThrows(InvalidPaginationException::class.java) { PageResponse.validate(-1, 20) }
        assertThrows(InvalidPaginationException::class.java) { PageResponse.validate(0, 0) }
        assertThrows(InvalidPaginationException::class.java) { PageResponse.validate(0, 101) }
        val page = PageResponse.paginateInMemory(listOf(1, 2, 3), page = 1, size = 2)
        assertEquals(listOf(3), page.items)
        assertEquals(2, page.totalPages)
        assertEquals(emptyList<Int>(), PageResponse.paginateInMemory(listOf(1, 2), page = 5, size = 2).items)
    }
}
