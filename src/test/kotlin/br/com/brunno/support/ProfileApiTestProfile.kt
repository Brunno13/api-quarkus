package br.com.brunno.support

import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.StoredAvatar
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserProfileRepository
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
        )
}

@Alternative
@ApplicationScoped
class TestProfileUserRepository : UserProfileRepository {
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

    init {
        reset()
    }

    fun reset() {
        users.clear()
        users[SELF_ID] = SELF
        users[OTHER_ID] = OTHER
    }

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
    ) = true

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
}

@Alternative
@ApplicationScoped
class InMemoryAvatarStorage : AvatarStorage {
    private val objects = ConcurrentHashMap<String, StoredAvatar>()

    fun reset() = objects.clear()

    override fun put(
        key: String,
        content: ByteArray,
        contentType: String,
    ) {
        objects[key] = StoredAvatar(content.copyOf(), contentType)
    }

    override fun get(key: String): StoredAvatar =
        objects[key]?.let { StoredAvatar(it.content.copyOf(), it.contentType) }
            ?: throw br.com.brunno.features.users.domain
                .AvatarNotFoundException()

    override fun delete(key: String) {
        objects.remove(key)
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
