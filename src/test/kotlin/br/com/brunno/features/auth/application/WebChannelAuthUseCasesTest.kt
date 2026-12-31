package br.com.brunno.features.auth.application

import br.com.brunno.features.auth.domain.AuthSession
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.AuthSessionStatus
import br.com.brunno.features.auth.domain.UserCredential
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

class WebChannelAuthUseCasesTest {
    private val user = User(UUID.randomUUID(), "Alice", "alice@example.com", setOf(UserRole.USER))
    private val webPolicy = SessionPolicy(28_800L, 1_800L)
    private val mobilePolicy = SessionPolicy(2_592_000L, 604_800L)
    private val webChannel3 =
        AuthChannelConfig(
            channel = AuthSessionChannel.WEB,
            sessionPolicy = webPolicy,
            accessTokenTtlSeconds = 300L,
            maxRotations = 500,
            maxActiveSessions = 3,
        )
    private val webChannel1 = webChannel3.copy(maxActiveSessions = 1)

    @Test
    fun `web login evicts oldest WEB session above maxActiveSessions without touching MOBILE`() {
        val clock = MutableClock(Instant.parse("2026-12-31T05:00:00Z"))
        val store = InMemorySessions()
        var seq = 0
        val useCase = createLoginUseCase(store, clock, nextHash = { "%064x".format(++seq) })

        val mobile = useCase.execute(user.email, "pw")
        clock.advanceSeconds(10)
        val w1 = useCase.executeForChannel(user.email, "pw", webChannel3)
        clock.advanceSeconds(10)
        val w2 = useCase.executeForChannel(user.email, "pw", webChannel3)
        clock.advanceSeconds(10)
        val w3 = useCase.executeForChannel(user.email, "pw", webChannel3)
        clock.advanceSeconds(10)
        val w4 = useCase.executeForChannel(user.email, "pw", webChannel3)

        assertEquals(AuthSessionStatus.ACTIVE, store.findById(mobile.session.id)?.status)
        assertEquals(AuthSessionStatus.REVOKED, store.findById(w1.session.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(w2.session.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(w3.session.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(w4.session.id)?.status)
    }

    @Test
    fun `signing failure revokes new WEB session and preserves primary failure if cleanup also fails`() {
        val clock = MutableClock(Instant.parse("2026-12-31T05:00:00Z"))
        val store = InMemorySessions()
        var seq = 0
        val healthy =
            createLoginUseCase(store, clock, nextHash = { "%064x".format(++seq) })
                .executeForChannel(user.email, "pw", webChannel1)

        val failing =
            createLoginUseCase(
                store,
                clock,
                nextHash = { "%064x".format(++seq) },
                failSigning = true,
            )
        assertThrows(IllegalStateException::class.java) {
            failing.executeForChannel(user.email, "pw", webChannel1)
        }
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(healthy.session.id)?.status)
        assertEquals(2, store.all().size)
        assertEquals(1, store.findActiveByUserIdAndChannel(user.id, AuthSessionChannel.WEB, clock.instant()).size)

        // When compensating revocation also fails, the primary signing failure is preserved with suppressed cleanup.
        store.failRevoke = true
        val thrown =
            assertThrows(IllegalStateException::class.java) {
                failing.executeForChannel(user.email, "pw", webChannel1)
            }
        assertEquals("boom", thrown.message)
        assertEquals(1, thrown.suppressed.size)
        store.failRevoke = false

        // When eviction lookup fails after signing, the newly opened session is revoked as compensation.
        val activeBefore = store.findActiveByUserIdAndChannel(user.id, AuthSessionChannel.WEB, clock.instant()).size
        store.failFindActive = true
        val evictionFailure =
            assertThrows(IllegalStateException::class.java) {
                createLoginUseCase(store, clock, nextHash = { "%064x".format(++seq) })
                    .executeForChannel(user.email, "pw", webChannel1)
            }
        assertEquals("active lookup failed", evictionFailure.message)
        store.failFindActive = false
        assertEquals(
            activeBefore,
            store.findActiveByUserIdAndChannel(user.id, AuthSessionChannel.WEB, clock.instant()).size,
        )
        assertEquals(AuthSessionStatus.REVOKED, store.all().last().status)
    }

    @Test
    fun `GetSessionUseCase returns channel-specific idleTimeoutSeconds`() {
        val now = Instant.parse("2026-12-31T05:00:00Z")
        val store = InMemorySessions()
        val mobile =
            store.create(
                AuthSession.open(
                    user.id,
                    "1".repeat(64),
                    now,
                    now.plusSeconds(2_592_000L),
                    now.plusSeconds(604_800L),
                    channel = AuthSessionChannel.MOBILE,
                ),
            )
        val web =
            store.create(
                AuthSession.open(
                    user.id,
                    "2".repeat(64),
                    now,
                    now.plusSeconds(28_800L),
                    now.plusSeconds(1_800L),
                    channel = AuthSessionChannel.WEB,
                ),
            )
        val users =
            object : UserRepository {
                override fun create(user: User): User = user

                override fun findById(id: UUID): User? = user.takeIf { it.id == id }

                override fun findByEmail(email: String): User? = null
            }
        val useCase = GetSessionUseCase(store, users, MutableClock(now), mobilePolicy, WebAuthPolicy.DEFAULT)

        assertEquals(604_800L, useCase.execute(user.id, mobile.id).idleTimeoutSeconds)
        assertEquals(1_800L, useCase.execute(user.id, web.id).idleTimeoutSeconds)
    }

    @Test
    fun `LogoutWebSessionUseCase isolates MOBILE and handles cookie-only and unknown tokens`() {
        val now = Instant.parse("2026-12-31T05:00:00Z")
        val store = InMemorySessions()
        val hashOf: (String) -> String = { raw -> "%064x".format(raw.hashCode().toLong() and 0xffffffffL) }
        val generator =
            object : RefreshTokenGenerator {
                override fun generate(): IssuedRefreshToken = IssuedRefreshToken("unused", "0".repeat(64))

                override fun hash(rawToken: String): String = hashOf(rawToken)
            }
        val logout = LogoutWebSessionUseCase(store, generator, MutableClock(now))

        val mobile =
            store.create(
                AuthSession.open(
                    user.id,
                    hashOf("mob"),
                    now,
                    now.plusSeconds(3600),
                    now.plusSeconds(1800),
                    channel = AuthSessionChannel.MOBILE,
                ),
            )
        val web =
            store.create(
                AuthSession.open(
                    user.id,
                    hashOf("web"),
                    now,
                    now.plusSeconds(3600),
                    now.plusSeconds(1800),
                    channel = AuthSessionChannel.WEB,
                ),
            )

        assertThrows(InvalidSessionException::class.java) { logout.execute(null, "mob") }
        assertThrows(InvalidSessionException::class.java) { logout.execute(user.id to mobile.id, null) }
        assertThrows(InvalidSessionException::class.java) { logout.execute(UUID.randomUUID() to web.id, null) }
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(mobile.id)?.status)
        assertEquals(AuthSessionStatus.ACTIVE, store.findById(web.id)?.status)

        // Unknown cookie is a safe no-op.
        logout.execute(null, "unknown")
        // Cookie-only revokes WEB session.
        logout.execute(null, "web")
        assertEquals(AuthSessionStatus.REVOKED, store.findById(web.id)?.status)
    }

    private fun createLoginUseCase(
        store: InMemorySessions,
        clock: Clock,
        nextHash: () -> String,
        failSigning: Boolean = false,
    ): LoginPersistedUserUseCase {
        val users =
            object : UserRepository {
                override fun create(user: User): User = user

                override fun findById(id: UUID): User? = user.takeIf { it.id == id }

                override fun findByEmail(email: String): User? = user.takeIf { it.email == email }
            }
        val creds =
            object : UserCredentialRepository {
                override fun findByUserId(userId: UUID): UserCredential = UserCredential(user.id, "hash")

                override fun create(credential: UserCredential): UserCredential = credential

                override fun updatePasswordHash(
                    userId: UUID,
                    newPasswordHash: String,
                ): Boolean = true
            }
        val hasher =
            object : PasswordHasher {
                override fun hash(rawPassword: String): String = "hash"

                override fun verify(
                    rawPassword: String,
                    encodedHash: String,
                ): Boolean = rawPassword == "pw"
            }
        val generator =
            object : RefreshTokenGenerator {
                override fun generate(): IssuedRefreshToken = nextHash().let { IssuedRefreshToken("tok-$it", it) }

                override fun hash(rawToken: String): String = rawToken
            }
        val issuer =
            object : TokenIssuer {
                override fun issue(
                    user: User,
                    sessionId: UUID,
                ): IssuedAccessToken = issue(user, sessionId, 900L)

                override fun issue(
                    user: User,
                    sessionId: UUID,
                    ttlSeconds: Long,
                ): IssuedAccessToken {
                    if (failSigning) error("boom")
                    return IssuedAccessToken("jwt-$ttlSeconds", ttlSeconds)
                }
            }
        return LoginPersistedUserUseCase(
            AuthenticatePersistedUserUseCase(users, creds, hasher),
            issuer,
            store,
            generator,
            mobilePolicy,
            clock,
        )
    }

    private class MutableClock(
        private var current: Instant,
    ) : Clock() {
        fun advanceSeconds(seconds: Long) {
            current = current.plusSeconds(seconds)
        }

        override fun instant(): Instant = current

        override fun getZone(): ZoneOffset = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = Clock.fixed(current, zone)
    }

    private class InMemorySessions : AuthSessionRepository {
        private val items = LinkedHashMap<UUID, AuthSession>()
        var failRevoke: Boolean = false
        var failFindActive: Boolean = false

        fun all(): Collection<AuthSession> = items.values

        override fun create(session: AuthSession): AuthSession = session.also { items[it.id] = it }

        override fun findById(id: UUID): AuthSession? = items[id]

        override fun findActiveByUserId(
            userId: UUID,
            now: Instant,
        ): List<AuthSession> {
            if (failFindActive) error("active lookup failed")
            return items.values.filter { it.userId == userId && it.isActiveAt(now) }
        }

        override fun findByTokenHash(tokenHash: String): AuthSession? =
            items.values.firstOrNull { it.currentTokenHash == tokenHash || tokenHash in it.usedTokenHashes }

        override fun rotateCurrentTokenHash(
            sessionId: UUID,
            expectedCurrentHash: String,
            newTokenHash: String,
            now: Instant,
            idleExpiresAt: Instant,
            userAgent: String?,
            ipAddress: String?,
            expectedChannel: AuthSessionChannel?,
            maxRotations: Int,
        ): AuthSession? = null

        override fun revokeIfActive(
            sessionId: UUID,
            now: Instant,
        ): Boolean {
            if (failRevoke) error("revoke failed")
            val existing = items[sessionId]
            return if (existing != null && existing.status == AuthSessionStatus.ACTIVE) {
                items[sessionId] = existing.revoked(now)
                true
            } else {
                false
            }
        }

        override fun revokeActiveByUserId(
            userId: UUID,
            excludeSessionId: UUID?,
            now: Instant,
        ): Long = 0L
    }
}
