package br.com.brunno.features.users.application

import br.com.brunno.features.users.domain.AvatarNotFoundException
import br.com.brunno.features.users.domain.AvatarStorage
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.StoredAvatar
import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserProfileRepository
import br.com.brunno.support.png
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

class ProfileUseCasesTest {
    private val userId = UUID.randomUUID()

    private fun avatar(
        key: String,
        contentType: String = "image/png",
    ): UserAvatar =
        UserAvatar(
            key = key,
            contentType = contentType,
            sizeBytes = png().size.toLong(),
            width = 1,
            height = 1,
            updatedAt = Instant.parse("2027-01-01T00:00:00Z"),
        )

    @Test
    fun `get profile returns the authenticated user`() {
        val repository = FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test"))

        val result = GetMyProfileUseCase(repository).execute(userId)

        assertEquals("Self", result.name)
    }

    @Test
    fun `get profile rejects unknown user`() {
        assertThrows(ProfileUserNotFoundException::class.java) {
            GetMyProfileUseCase(FakeUserRepository(null)).execute(userId)
        }
    }

    @Test
    fun `update name trims and persists`() {
        val repository = FakeUserRepository(User(id = userId, name = "Old", email = "self@example.test"))

        val result = UpdateMyProfileNameUseCase(repository).execute(userId, "  New Name  ")

        assertEquals("New Name", result.name)
        assertEquals("New Name", repository.findById(userId)?.name)
    }

    @Test
    fun `update name rejects blank and oversized names`() {
        val repository = FakeUserRepository(User(id = userId, name = "Old", email = "self@example.test"))
        val useCase = UpdateMyProfileNameUseCase(repository)

        assertThrows(InvalidProfileNameException::class.java) { useCase.execute(userId, "   ") }
        assertThrows(InvalidProfileNameException::class.java) {
            useCase.execute(userId, "x".repeat(ProfileLimits.MAX_PROFILE_NAME_LENGTH + 1))
        }
    }

    @Test
    fun `replace avatar stores object then swaps reference`() {
        val repository = FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test"))
        val storage = FakeAvatarStorage()

        val result = ReplaceMyAvatarUseCase(repository, storage, "avatars/").execute(userId, png())

        assertNotNullAvatar(result)
        assertEquals("image/png", result.avatar?.contentType)
        assertTrue(result.avatar!!.key.startsWith("avatars/"))
        assertEquals(1, storage.objects.size)
    }

    @Test
    fun `replace avatar preserves previous object reference when storage fails`() {
        val previous = avatar("avatars/previous")
        val repository =
            FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test", avatar = previous))
        val storage = FakeAvatarStorage(failOnPut = true)

        assertThrows(AvatarStorageException::class.java) {
            ReplaceMyAvatarUseCase(repository, storage, "avatars/").execute(userId, png())
        }

        assertEquals(previous, repository.findById(userId)?.avatar)
    }

    @Test
    fun `replace avatar deletes new object when the swap is rejected`() {
        val repository = FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test"))
        repository.swapResult = false
        val storage = FakeAvatarStorage()

        assertThrows(ProfileConflictException::class.java) {
            ReplaceMyAvatarUseCase(repository, storage, "avatars/").execute(userId, png())
        }

        assertTrue(storage.objects.isEmpty())
    }

    @Test
    fun `replace avatar deletes previous object after successful swap`() {
        val previous = avatar("avatars/previous")
        val repository =
            FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test", avatar = previous))
        val storage = FakeAvatarStorage()
        storage.put("avatars/previous", png(), "image/png")

        ReplaceMyAvatarUseCase(repository, storage, "avatars/").execute(userId, png())

        assertEquals(1, storage.objects.size)
        assertTrue("avatars/previous" !in storage.objects)
    }

    @Test
    fun `get avatar returns stored bytes`() {
        val repository =
            FakeUserRepository(
                User(id = userId, name = "Self", email = "self@example.test", avatar = avatar("avatars/one")),
            )
        val storage = FakeAvatarStorage()
        storage.put("avatars/one", png(), "image/png")

        val result = GetMyAvatarUseCase(repository, storage).execute(userId)

        assertArrayEquals(png(), result.content)
        assertEquals("image/png", result.contentType)
    }

    @Test
    fun `download rejects damaged bytes and inconsistent metadata`() {
        val photo = avatar("avatars/one").copy(sizeBytes = png().size.toLong())
        val user = User(id = userId, name = "Self", email = "self@example.test", avatar = photo)
        val storage = FakeAvatarStorage()
        val get = GetMyAvatarUseCase(FakeUserRepository(user), storage)
        storage.put(photo.key, ByteArray(png().size), "image/png")
        assertThrows(AvatarStorageException::class.java) { get.execute(userId) }
        storage.put(photo.key, png(), "text/html")
        assertThrows(AvatarStorageException::class.java) { get.execute(userId) }
        storage.put(photo.key, png(), "image/png")
        for (bad in listOf(photo.copy(sizeBytes = 1), photo.copy(height = 5), photo.copy(contentType = "text/html"))) {
            assertThrows(AvatarStorageException::class.java) {
                GetMyAvatarUseCase(FakeUserRepository(user.copy(avatar = bad)), storage).execute(userId)
            }
        }
    }

    @Test
    fun `writes return the concurrent sibling field from the committed profile`() {
        val user = User(id = userId, name = "Old", email = "self@example.test")
        val photo = avatar("avatars/other")
        val repository = FakeUserRepository(user)
        repository.beforeWrite = { it.copy(avatar = photo) }
        val renamed = UpdateMyProfileNameUseCase(repository).execute(userId, "New")
        assertEquals(photo, renamed.avatar)
        repository.beforeWrite = { it.copy(name = "Latest") }
        val uploaded = ReplaceMyAvatarUseCase(repository, FakeAvatarStorage(), "avatars/").execute(userId, png())
        assertEquals("Latest", uploaded.name)
    }

    @Test
    fun `get avatar without avatar returns not found`() {
        val repository = FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test"))

        assertThrows(ProfileAvatarNotFoundException::class.java) {
            GetMyAvatarUseCase(repository, FakeAvatarStorage()).execute(userId)
        }
    }

    @Test
    fun `get avatar maps missing storage object to not found`() {
        val repository =
            FakeUserRepository(
                User(
                    id = userId,
                    name = "Self",
                    email = "self@example.test",
                    avatar = avatar("avatars/missing"),
                ),
            )

        assertThrows(ProfileAvatarNotFoundException::class.java) {
            GetMyAvatarUseCase(repository, FakeAvatarStorage()).execute(userId)
        }
    }

    @Test
    fun `remove avatar clears reference and deletes object`() {
        val repository =
            FakeUserRepository(
                User(id = userId, name = "Self", email = "self@example.test", avatar = avatar("avatars/one")),
            )
        val storage = FakeAvatarStorage()
        storage.put("avatars/one", png(), "image/png")

        RemoveMyAvatarUseCase(repository, storage).execute(userId)

        assertNull(repository.findById(userId)?.avatar)
        assertTrue(storage.objects.isEmpty())
    }

    @Test
    fun `remove avatar is idempotent without an avatar`() {
        val repository = FakeUserRepository(User(id = userId, name = "Self", email = "self@example.test"))
        val storage = FakeAvatarStorage()

        RemoveMyAvatarUseCase(repository, storage).execute(userId)

        assertTrue(storage.deleteCalls.isEmpty())
    }

    private fun assertNotNullAvatar(user: User) {
        org.junit.jupiter.api.Assertions
            .assertNotNull(user.avatar)
    }

    private class FakeUserRepository(
        initial: User?,
    ) : UserProfileRepository {
        private var stored: User? = initial
        var beforeWrite: (User) -> User = { it }
        var swapResult = true

        override fun findById(id: UUID): User? = stored?.takeIf { it.id == id }

        override fun findByEmail(email: String): User? = null

        override fun create(user: User): User {
            stored = user
            return user
        }

        override fun updateName(
            id: UUID,
            name: String,
        ): User? {
            val current = stored?.let(beforeWrite)
            if (current == null || current.id != id) return null
            stored = current.copy(name = name)
            return stored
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
            val current = stored?.let(beforeWrite)
            val matches = current != null && current.id == id && current.avatar?.key == expectedKey && swapResult
            if (!matches) return null
            stored = current.copy(avatar = avatar)
            return stored
        }
    }

    private class FakeAvatarStorage(
        private val failOnPut: Boolean = false,
    ) : AvatarStorage {
        val objects = mutableMapOf<String, StoredAvatar>()
        val deleteCalls = mutableListOf<String>()

        override fun put(
            key: String,
            content: ByteArray,
            contentType: String,
        ) {
            if (failOnPut) throw AvatarStorageException()
            objects[key] = StoredAvatar(content.copyOf(), contentType)
        }

        override fun get(key: String): StoredAvatar = objects[key] ?: throw AvatarNotFoundException()

        override fun delete(key: String) {
            deleteCalls.add(key)
            objects.remove(key)
        }
    }
}
