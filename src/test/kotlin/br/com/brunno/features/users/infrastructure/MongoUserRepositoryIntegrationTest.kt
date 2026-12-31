package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserProfileRepository
import br.com.brunno.features.users.domain.UserRole
import br.com.brunno.support.MongoIntegrationTestProfile
import com.mongodb.MongoException
import com.mongodb.client.MongoClient
import com.mongodb.client.model.Filters
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import jakarta.inject.Inject
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.util.UUID

@QuarkusTest
@TestProfile(MongoIntegrationTestProfile::class)
@Tag("mongodb-integration")
class MongoUserRepositoryIntegrationTest {
    @Inject
    lateinit var repository: UserProfileRepository

    @Inject
    lateinit var mongoUsers: MongoUserRepository

    @Inject
    lateinit var adminUsers: UserAdminRepository

    @Inject
    lateinit var mongoClient: MongoClient

    @ConfigProperty(name = "quarkus.mongodb.database")
    lateinit var databaseName: String

    @Test
    fun `creates and retrieves user from MongoDB`() {
        val id = UUID.randomUUID()

        val user =
            User(
                id = id,
                name = "Integration Admin",
                email = "  ADMIN@Example.COM  ",
                roles = setOf(UserRole.USER, UserRole.ADMIN),
            )

        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection("users")

        try {
            // Create
            val created = repository.create(user)

            assertEquals(id, created.id)
            assertEquals("admin@example.com", created.email)
            assertEquals(user.roles, created.roles)

            // Find by UUID
            val byId = repository.findById(id)

            assertNotNull(byId)
            assertEquals(id, byId?.id)
            assertEquals(created, byId)

            // Find by normalized email
            val byEmail =
                repository.findByEmail(
                    "  ADMIN@EXAMPLE.COM  ",
                )

            assertNotNull(byEmail)
            assertEquals(id, byEmail?.id)
            assertEquals(created, byEmail)

            // Inspect BSON representation
            val document =
                collection
                    .find(Filters.eq("_id", id.toString()))
                    .first()

            assertNotNull(document)
            assertEquals(
                id.toString(),
                document?.getString("_id"),
            )
            assertEquals(
                "admin@example.com",
                document?.getString("email"),
            )
        } finally {
            // Remove only the document created by this test.
            collection.deleteOne(
                Filters.eq("_id", id.toString()),
            )
        }
    }

    @Test
    fun `returns null when user id does not exist`() {
        val unknownId = UUID.randomUUID()

        val result = repository.findById(unknownId)

        assertNull(result)
    }

    @Test
    fun `returns null when user email does not exist`() {
        val unknownEmail = "  MISSING-${UUID.randomUUID()}@EXAMPLE.COM  "

        val result = repository.findByEmail(unknownEmail)

        assertNull(result)
    }

    @Test
    fun `rejects duplicate user emails`() {
        val originalId = UUID.randomUUID()
        val duplicateId = UUID.randomUUID()
        val email = "duplicate-${UUID.randomUUID()}@example.com"

        val original =
            User(
                id = originalId,
                name = "Original User",
                email = email,
                roles = setOf(UserRole.USER),
            )

        val duplicate =
            User(
                id = duplicateId,
                name = "Duplicate User",
                email = email,
                roles = setOf(UserRole.USER),
            )

        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection("users")

        try {
            repository.create(original)

            val error =
                assertThrows(
                    UserEmailAlreadyExistsException::class.java,
                ) {
                    repository.create(duplicate)
                }

            val cause = error.cause

            assertEquals(true, cause is MongoException)
            // MongoDB duplicate key error (E11000).
            assertEquals(11000, (cause as MongoException).code)

            // The original user must remain unchanged.
            assertEquals(
                originalId,
                repository.findByEmail(email)?.id,
            )

            // The duplicate must not have been persisted.
            assertNull(repository.findById(duplicateId))
        } finally {
            // Clean up only documents belonging to this test.
            collection.deleteOne(
                Filters.eq("_id", originalId.toString()),
            )

            collection.deleteOne(
                Filters.eq("_id", duplicateId.toString()),
            )
        }
    }

    @Test
    fun `updates name and persists the change`() {
        val id = UUID.randomUUID()
        val user = User(id = id, name = "Before Rename", email = "rename-${UUID.randomUUID()}@example.com")

        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection("users")

        try {
            repository.create(user)

            assertEquals("After Rename", repository.updateName(id, "After Rename")?.name)
            assertEquals("After Rename", repository.findById(id)?.name)
            assertNull(repository.updateName(UUID.randomUUID(), "Missing"))
        } finally {
            collection.deleteOne(Filters.eq("_id", id.toString()))
        }
    }

    @Test
    fun `replaces avatar with compare-and-swap semantics`() {
        val id = UUID.randomUUID()
        val email = "avatar-${UUID.randomUUID()}@example.com"
        val user = User(id = id, name = "Avatar User", email = email)

        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection("users")

        try {
            repository.create(user)
            val first =
                UserAvatar(
                    key = "avatars/first",
                    contentType = "image/png",
                    sizeBytes = 10L,
                    width = 1,
                    height = 1,
                    updatedAt = java.time.Instant.parse("2027-01-01T00:00:00Z"),
                )
            val second = first.copy(key = "avatars/second")

            // A pending upload cannot be activated after retirement.
            assertEquals(true, repository.reserveAvatar(id, "avatars/aborted"))
            assertEquals(false, repository.reserveAvatar(id, first.key))
            assertEquals(true, repository.retireAvatar(id, "avatars/aborted"))
            assertNull(repository.updateAvatar(id, null, first.copy(key = "avatars/aborted")))
            repository.acknowledgeDeletion(id, "avatars/aborted")
            assertEquals(true, repository.reserveAvatar(id, first.key))
            assertNotNull(repository.updateAvatar(id, null, first))
            assertEquals(first, repository.findById(id)?.avatar)

            assertEquals(false, repository.retireAvatar(id, first.key))
            assertEquals(true, repository.reserveAvatar(id, second.key))
            // Stale expected key is rejected and leaves the stored avatar intact.
            assertNull(repository.updateAvatar(id, null, second))
            assertEquals(first, repository.findById(id)?.avatar)

            // Current key swaps to the new avatar.
            val renamed = repository.updateName(id, "Concurrent")
            assertEquals(first, renamed?.avatar)
            val swapped = repository.updateAvatar(id, "avatars/first", second)
            assertEquals("Concurrent", swapped?.name)
            assertEquals(second, swapped?.avatar)
            assertEquals(second, repository.findById(id)?.avatar)

            assertEquals(true, repository.retireAvatar(id, first.key))
            repository.acknowledgeDeletion(id, first.key)
            assertEquals(false, repository.retireAvatar(id, first.key))
            assertEquals(false, repository.retireAvatar(id, second.key))
            // Clearing requires the current key and removes the reference.
            assertNotNull(repository.updateAvatar(id, "avatars/second", null))
            assertEquals(true, repository.retireAvatar(id, second.key))
            assertEquals(null, repository.findById(id)?.avatar)
        } finally {
            collection.deleteOne(Filters.eq("_id", id.toString()))
        }
    }

    @Test
    fun `cleanup retries after failure and recovers only abandoned uploads`() {
        val id = UUID.randomUUID()
        val collection = mongoClient.getDatabase(databaseName).getCollection("users")
        val active = "avatars/$id"
        val orphan = "avatars/abandoned-$id"
        val deleted = mutableListOf<String>()
        val storage =
            object : br.com.brunno.features.users.domain.AvatarStorage by br.com.brunno.support
                .InMemoryAvatarStorage() {
                override fun delete(key: String) {
                    deleted.add(key)
                    if (deleted.size == 1) throw IllegalStateException("simulated outage")
                }
            }
        try {
            repository.create(User(id = id, name = "Profile", email = "$id@example.test"))
            assertEquals(true, repository.reserveAvatar(id, active))
            assertNotNull(
                repository.updateAvatar(
                    id,
                    null,
                    br.com.brunno.support
                        .seedSelfAvatar()
                        .copy(key = active),
                ),
            )
            assertEquals(true, repository.reserveAvatar(id, orphan))
            val worker = AvatarCleanupWorker(mongoUsers, storage, false)
            worker.retry()
            assertEquals(emptyList<String>(), deleted)
            worker.retry(java.util.Date(Long.MAX_VALUE))
            assertEquals(listOf(orphan), deleted)
            val restarted = AvatarCleanupWorker(mongoUsers, storage, false)
            restarted.retry()
            restarted.retry()
            assertEquals(listOf(orphan, orphan), deleted)
            assertEquals(active, repository.findById(id)?.avatar?.key)
        } finally {
            collection.deleteOne(Filters.eq("_id", id.toString()))
        }
    }

    @Test
    fun `malformed queue entry does not prevent another user cleanup`() {
        val users = mongoClient.getDatabase(databaseName).getCollection("users")
        val id = UUID.randomUUID()
        val malformed = "invalid-$id"
        val key = "avatars/$id"
        val storage =
            br.com.brunno.support
                .InMemoryAvatarStorage()
        try {
            users.insertOne(
                org.bson
                    .Document("_id", malformed)
                    .append("email", "$malformed@example.test")
                    .append("avatarDeletes", listOf("avatars/invalid")),
            )
            repository.create(User(id = id, name = "Valid", email = "$id@example.test"))
            storage.put(key, byteArrayOf(1), "image/png")
            assertEquals(true, repository.reserveAvatar(id, key))
            assertEquals(true, repository.retireAvatar(id, key))
            AvatarCleanupWorker(mongoUsers, storage, false).retry()
            assertEquals(false, repository.retireAvatar(id, key))
            assertThrows(br.com.brunno.features.users.domain.AvatarNotFoundException::class.java) { storage.get(key) }
        } finally {
            users.deleteOne(Filters.eq("_id", malformed))
            users.deleteOne(Filters.eq("_id", id.toString()))
        }
    }

    @Test
    fun `rejects duplicate emails after normalization`() {
        val originalId = UUID.randomUUID()
        val duplicateId = UUID.randomUUID()

        val suffix = UUID.randomUUID().toString()
        val normalizedEmail = "admin-$suffix@example.com"

        val original =
            User(
                id = originalId,
                name = "Original Admin",
                email = "  ADMIN-$suffix@EXAMPLE.COM  ",
                roles = setOf(UserRole.ADMIN),
            )

        val duplicate =
            User(
                id = duplicateId,
                name = "Duplicate Admin",
                email = normalizedEmail,
                roles = setOf(UserRole.ADMIN),
            )

        val collection =
            mongoClient
                .getDatabase(databaseName)
                .getCollection("users")

        try {
            val created = repository.create(original)

            assertEquals(normalizedEmail, created.email)

            val error =
                assertThrows(
                    UserEmailAlreadyExistsException::class.java,
                ) {
                    repository.create(duplicate)
                }

            val cause = error.cause

            assertEquals(true, cause is MongoException)
            assertEquals(11000, (cause as MongoException).code)

            // Only the original user must exist.
            assertEquals(
                originalId,
                repository.findByEmail(normalizedEmail)?.id,
            )

            assertNull(repository.findById(duplicateId))

            // Verify the normalized value stored in MongoDB.
            val document =
                collection
                    .find(Filters.eq("_id", originalId.toString()))
                    .first()

            assertNotNull(document)
            assertEquals(
                normalizedEmail,
                document?.getString("email"),
            )
        } finally {
            collection.deleteOne(
                Filters.eq("_id", originalId.toString()),
            )

            collection.deleteOne(
                Filters.eq("_id", duplicateId.toString()),
            )
        }
    }

    @Test
    fun `admin user repository supports literal search, pagination, updates, status, login time and counts`() {
        val suffix = UUID.randomUUID().toString().take(8)
        val u1 = User(UUID.randomUUID(), "Alpha+$suffix", "alpha-$suffix@example.test", setOf(UserRole.ADMIN))
        val u2 = User(UUID.randomUUID(), "Beta $suffix", "beta-$suffix@example.test", setOf(UserRole.USER))
        val collection = mongoClient.getDatabase(databaseName).getCollection("users")
        try {
            repository.create(u1)
            repository.create(u2)
            assertEquals(2, adminUsers.findByIds(setOf(u1.id, u2.id)).size)

            // Literal regex metacharacters (`+`) match only Alpha+ and never act as wildcard.
            val literal = adminUsers.findPage(UserAdminQuery(page = 0, size = 10, search = "Alpha+$suffix"))
            assertEquals(1L, literal.totalItems)
            assertEquals(u1.id, literal.items.single().id)
            assertEquals(0L, adminUsers.findPage(UserAdminQuery(search = ".*+?")).totalItems)

            val updated = adminUsers.update(u2.id, "Beta Renamed", "beta2-$suffix@example.test", setOf(UserRole.ADMIN))
            assertEquals("Beta Renamed", updated?.name)
            assertThrows(UserEmailAlreadyExistsException::class.java) {
                adminUsers.update(u2.id, "Clash", u1.email, setOf(UserRole.USER))
            }

            val disabled = adminUsers.updateEnabled(u2.id, false)
            assertEquals(false, disabled?.enabled)
            val loginAt = java.time.Instant.parse("2026-12-31T12:34:56Z")
            adminUsers.recordLastLogin(u1.id, loginAt)
            assertEquals(loginAt, repository.findById(u1.id)?.lastLoginAt)

            assertEquals(true, adminUsers.countAll() >= 2L)
            assertEquals(true, adminUsers.countActive() >= 1L)
            assertEquals(true, adminUsers.countActiveAdmins() >= 1L)
        } finally {
            collection.deleteMany(Filters.`in`("_id", listOf(u1.id.toString(), u2.id.toString())))
        }
    }
}
