package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.UUID

class MongoUserMapperTest {
    @Test
    fun `maps domain user to MongoDB document`() {
        val id = UUID.randomUUID()

        val user =
            User(
                id = id,
                name = "Example Admin",
                email = "admin@example.com",
                roles = setOf(UserRole.USER, UserRole.ADMIN),
            )

        val document = MongoUserMapper.toDocument(user)

        assertEquals(id.toString(), document.id)
        assertEquals(user.name, document.name)
        assertEquals(user.email, document.email)
        assertEquals(listOf("ADMIN", "USER"), document.roles)
    }

    @Test
    fun `restores domain user from MongoDB document`() {
        val id = UUID.randomUUID()

        val document =
            MongoUserDocument().apply {
                this.id = id.toString()
                name = "Example User"
                email = "user@example.com"
                roles = listOf("USER")
            }

        val user = MongoUserMapper.toDomain(document)

        assertEquals(id, user.id)
        assertEquals(document.name, user.name)
        assertEquals(document.email, user.email)
        assertEquals(setOf(UserRole.USER), user.roles)
    }

    @Test
    fun `rejects document without identifier`() {
        val document = MongoUserDocument()

        assertThrows(IllegalArgumentException::class.java) {
            MongoUserMapper.toDomain(document)
        }
    }

    @Test
    fun `rejects unknown user role`() {
        val document =
            MongoUserDocument().apply {
                id = UUID.randomUUID().toString()
                name = "Example User"
                email = "user@example.com"
                roles = listOf("UNKNOWN_ROLE")
            }

        assertThrows(IllegalArgumentException::class.java) {
            MongoUserMapper.toDomain(document)
        }
    }

    @Test
    fun `maps avatar metadata through the MongoDB document`() {
        val id = UUID.randomUUID()
        val avatar =
            br.com.brunno.features.users.domain.UserAvatar(
                key = "avatars/abc",
                contentType = "image/png",
                sizeBytes = 42L,
                width = 10,
                height = 20,
                updatedAt = java.time.Instant.parse("2027-01-01T00:00:00Z"),
            )
        val user =
            User(
                id = id,
                name = "With Avatar",
                email = "avatar@example.com",
                avatar = avatar,
            )

        val document = MongoUserMapper.toDocument(user)
        val restored = MongoUserMapper.toDomain(document)

        assertEquals(avatar, restored.avatar)
        assertEquals("avatars/abc", document.avatar?.key)
        assertEquals("2027-01-01T00:00:00Z", document.avatar?.updatedAt)
    }

    @Test
    fun `maps user without avatar to a null document field`() {
        val user =
            User(
                id = UUID.randomUUID(),
                name = "No Avatar",
                email = "noavatar@example.com",
            )

        val document = MongoUserMapper.toDocument(user)

        assertEquals(null, document.avatar)
        assertEquals(null, MongoUserMapper.toDomain(document).avatar)
    }

    @Test
    fun `stores normalized email in MongoDB document`() {
        val user =
            User(
                id = UUID.randomUUID(),
                name = "Example Admin",
                email = "  ADMIN@Example.COM  ",
            )

        val document = MongoUserMapper.toDocument(user)

        assertEquals("admin@example.com", document.email)
    }
}
