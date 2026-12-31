package br.com.brunno.support

import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.StoredAvatar
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminPage
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserProfileRepository
import br.com.brunno.features.users.domain.UserRole
import io.quarkus.test.junit.QuarkusTestProfile
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Alternative
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** HTTP test profile for the self-profile API: no MongoDB and no real storage. */
class ProfileApiTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
            "app.storage.s3.enabled" to "false",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestProfileUserRepository::class.java,
            InMemoryAvatarStorage::class.java,
            TestAvatarChangeRateLimiter::class.java,
        )
}

@Alternative
@ApplicationScoped
class TestProfileUserRepository :
    UserProfileRepository,
    UserAdminRepository {
    companion object {
        val SELF_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000101")
        val OTHER_ID: UUID = UUID.fromString("00000000-0000-0000-0000-000000000102")

        val SELF =
            User(
                id = SELF_ID,
                name = "Profile Self",
                email = "self@example.test",
            )

        val OTHER =
            User(
                id = OTHER_ID,
                name = "Profile Other",
                email = "other@example.test",
            )
    }

    private val users = ConcurrentHashMap<UUID, User>()
    private val reservations =
        java.util.concurrent.atomic
            .AtomicInteger(0)

    init {
        reset()
    }

    fun reset() {
        users.clear()
        reservations.set(0)
        users[SELF_ID] = SELF
        users[OTHER_ID] = OTHER
    }

    fun reserveCount(): Int = reservations.get()

    fun replaceUser(user: User) {
        users[user.id] = user
    }

    override fun findById(id: UUID): User? = users[id]

    override fun findByEmail(email: String): User? = users.values.firstOrNull { it.email == email }

    override fun create(user: User): User {
        users[user.id] = user
        return user
    }

    override fun updateName(
        id: UUID,
        name: String,
    ): User? {
        val current = users[id]
        if (current == null) return null
        users[id] = current.copy(name = name)
        return users[id]
    }

    override fun reserveAvatar(
        id: UUID,
        key: String,
    ): Boolean {
        reservations.incrementAndGet()
        return true
    }

    override fun retireAvatar(
        id: UUID,
        key: String,
    ) = findById(id)?.avatar?.key != key

    override fun acknowledgeDeletion(
        id: UUID,
        key: String,
    ) = Unit

    override fun updateAvatar(
        id: UUID,
        expectedKey: String?,
        avatar: UserAvatar?,
    ): User? {
        val current = users[id]
        if (current == null || current.avatar?.key != expectedKey) return null
        users[id] = current.copy(avatar = avatar)
        return users[id]
    }

    override fun findPage(query: UserAdminQuery): UserAdminPage {
        val term = query.search?.trim()?.takeIf { it.isNotEmpty() }
        val filtered =
            users.values
                .filter { user ->
                    (
                        term == null ||
                            user.name.contains(term, ignoreCase = true) ||
                            user.email.contains(term, ignoreCase = true)
                    ) &&
                        (query.role == null || query.role in user.roles) &&
                        (query.enabled == null || user.enabled == query.enabled)
                }.sortedWith(compareBy<User>({ it.email }, { it.id }))
        val from = query.page.toLong() * query.size.toLong()
        val pageItems =
            if (from >= filtered.size.toLong()) {
                emptyList()
            } else {
                filtered.subList(from.toInt(), minOf(filtered.size, from.toInt() + query.size))
            }
        return UserAdminPage(pageItems, filtered.size.toLong())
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
    ): User? {
        val current = users[id] ?: return null
        val normalized = UserEmail.normalize(email)
        if (users.values.any { it.id != id && it.email == normalized }) {
            throw UserEmailAlreadyExistsException()
        }
        val updated = current.copy(name = name, email = normalized, roles = roles)
        users[id] = updated
        return updated
    }

    override fun updateEnabled(
        id: UUID,
        enabled: Boolean,
    ): User? {
        val current = users[id] ?: return null
        val updated = current.copy(enabled = enabled)
        users[id] = updated
        return updated
    }

    override fun recordLastLogin(
        id: UUID,
        at: Instant,
    ) {
        users.computeIfPresent(id) { _, current -> current.copy(lastLoginAt = at) }
    }

    override fun countAll(): Long = users.size.toLong()

    override fun countActive(): Long = users.values.count { it.enabled }.toLong()

    override fun countActiveAdmins(): Long = users.values.count { it.enabled && UserRole.ADMIN in it.roles }.toLong()
}

@Alternative
@ApplicationScoped
class InMemoryAvatarStorage : AvatarStorage {
    private val objects = ConcurrentHashMap<String, StoredAvatar>()
    private val puts =
        java.util.concurrent.atomic
            .AtomicInteger(0)
    private val deletes =
        java.util.concurrent.atomic
            .AtomicInteger(0)

    fun reset() {
        objects.clear()
        puts.set(0)
        deletes.set(0)
    }

    fun putCount(): Int = puts.get()

    fun deleteCount(): Int = deletes.get()

    override fun put(
        key: String,
        content: ByteArray,
        contentType: String,
    ) {
        puts.incrementAndGet()
        objects[key] = StoredAvatar(content.copyOf(), contentType)
    }

    override fun get(key: String): StoredAvatar =
        objects[key]?.let { StoredAvatar(it.content.copyOf(), it.contentType) }
            ?: throw br.com.brunno.features.users.domain
                .AvatarNotFoundException()

    override fun delete(key: String) {
        deletes.incrementAndGet()
        objects.remove(key)
    }
}

@Alternative
@ApplicationScoped
class TestAvatarChangeRateLimiter : AvatarChangeRateLimiter {
    private val userCounts = ConcurrentHashMap<UUID, Int>()
    private val originCounts = ConcurrentHashMap<String, Int>()

    @Volatile
    private var maxPerUser: Int? = null

    @Volatile
    private var maxPerOrigin: Int? = null

    @Volatile
    private var retryAfterSeconds: Long = 900L

    @Volatile
    private var failure: RuntimeException? = null

    @Volatile
    private var observedClientIp: String? = null

    fun reset() {
        userCounts.clear()
        originCounts.clear()
        maxPerUser = null
        maxPerOrigin = null
        retryAfterSeconds = 900L
        failure = null
        observedClientIp = null
    }

    fun lastClientIp(): String? = observedClientIp

    fun limitPerUser(
        maxAttempts: Int,
        retryAfterSeconds: Long = 900L,
    ) {
        userCounts.clear()
        originCounts.clear()
        maxPerUser = maxAttempts
        maxPerOrigin = null
        this.retryAfterSeconds = retryAfterSeconds
        failure = null
    }

    fun limitPerOrigin(
        maxAttempts: Int,
        retryAfterSeconds: Long = 900L,
    ) {
        userCounts.clear()
        originCounts.clear()
        maxPerUser = null
        maxPerOrigin = maxAttempts
        this.retryAfterSeconds = retryAfterSeconds
        failure = null
    }

    fun failWith(exception: RuntimeException) {
        failure = exception
    }

    override fun reserveAttempt(
        userId: UUID,
        clientIp: String,
    ): AvatarChangeRateLimitDecision {
        observedClientIp = clientIp
        failure?.let { throw it }
        val originRejected =
            maxPerOrigin?.let { originLimit ->
                (originCounts.merge(clientIp, 1, Int::plus) ?: 1) > originLimit
            } == true
        val userRejected =
            !originRejected &&
                maxPerUser?.let { userLimit ->
                    (userCounts.merge(userId, 1, Int::plus) ?: 1) > userLimit
                } == true
        return if (originRejected || userRejected) {
            AvatarChangeRateLimitDecision.Rejected(retryAfterSeconds)
        } else {
            AvatarChangeRateLimitDecision.Allowed
        }
    }
}

@Alternative
@ApplicationScoped
class FailingAvatarStorage : AvatarStorage {
    override fun put(
        key: String,
        content: ByteArray,
        contentType: String,
    ) = throw AvatarStorageException()

    override fun get(key: String): StoredAvatar = throw AvatarStorageException()

    override fun delete(key: String) = throw AvatarStorageException()
}

class ProfileStorageFailureTestProfile : QuarkusTestProfile {
    override fun getConfigOverrides(): Map<String, String> =
        mapOf(
            "app.persistence.mongodb.enabled" to "true",
            "quarkus.mongodb.devservices.enabled" to "false",
            "quarkus.mongodb.health.enabled" to "false",
            "mp.jwt.verify.issuer" to "api-quarkus",
            "app.storage.s3.enabled" to "false",
        )

    override fun getEnabledAlternatives(): Set<Class<*>> =
        setOf(
            TestProfileUserRepository::class.java,
            FailingAvatarStorage::class.java,
        )
}

/** Seeds a stored avatar for [TestProfileUserRepository.SELF] directly. */
fun seedSelfAvatar(
    key: String = "avatars/seeded",
    contentType: String = "image/png",
): UserAvatar =
    UserAvatar(
        key = key,
        contentType = contentType,
        sizeBytes = 1L,
        width = 1,
        height = 1,
        updatedAt = Instant.parse("2027-01-01T00:00:00Z"),
    )
