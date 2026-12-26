package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.AvatarChangeRateLimitPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.Base64

class ProductionAvatarRateLimitSettingsTest {
    private val policy = AvatarChangeRateLimitPolicy()
    private val secretA = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 3).toByte() })
    private val secretB = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 9).toByte() })
    private val secretC = Base64.getEncoder().encodeToString(ByteArray(48) { (it + 17).toByte() })

    @Test
    fun `falls back to shared auth HMAC key and its rotation when dedicated key is omitted`() {
        val switchTime = "2030-03-15T12:00:00Z"
        val switchEpoch = Instant.parse(switchTime).epochSecond

        val settings =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
                fallbackNextSecret = secretB,
                fallbackSwitchAt = switchTime,
            )

        val before = settings.selectHasher(switchEpoch - 1).bucketKey("user", "u1", 1L)
        val at = settings.selectHasher(switchEpoch).bucketKey("user", "u1", 1L)
        assertNotEquals(before, at)
        assertFalse(settings.toString().contains(secretA))
        assertFalse(settings.toString().contains(secretB))
    }

    @Test
    fun `prefers dedicated avatar HMAC key over fallback secret`() {
        val dedicated =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                dedicatedSecret = secretC,
                fallbackSecret = secretA,
                fallbackNextSecret = secretB,
                fallbackSwitchAt = "2030-03-15T12:00:00Z",
            )
        val fallbackOnly =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
            )

        val probeEpoch = Instant.parse("2031-01-01T00:00:00Z").epochSecond
        val dedicatedKey = dedicated.selectHasher(probeEpoch).bucketKey("user", "u1", 1L)
        val fallbackKey = fallbackOnly.selectHasher(probeEpoch).bucketKey("user", "u1", 1L)
        assertNotEquals(dedicatedKey, fallbackKey)
        assertEquals(policy, dedicated.policy)
    }

    @Test
    fun `rejects dedicated rotation configured without dedicated current secret`() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                dedicatedNextSecret = secretB,
                dedicatedSwitchAt = "2030-03-15T12:00:00Z",
                fallbackSecret = secretA,
            )
        }
    }

    @Test
    fun `rejects missing invalid oversized or identical HMAC secrets and malformed switch timestamps`() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(policy = policy)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(policy = policy, fallbackSecret = "not-base64!!!")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = Base64.getEncoder().encodeToString(ByteArray(16) { 1 }),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = Base64.getEncoder().encodeToString(ByteArray(129) { 1 }),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
                fallbackNextSecret = secretB,
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
                fallbackNextSecret = secretA,
                fallbackSwitchAt = "2030-03-15T12:00:00Z",
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
                fallbackNextSecret = secretB,
                fallbackSwitchAt = "2030-03-15T12:00:00.500Z",
            )
        }
    }

    @Test
    fun `blank dedicated secret falls back cleanly and rejects orphaned dedicated rotation`() {
        val withBlank =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                dedicatedSecret = "   ",
                fallbackSecret = secretA,
            )
        val directFallback =
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                fallbackSecret = secretA,
            )

        assertEquals(
            directFallback.selectHasher(1000L).bucketKey("user", "u1", 1L),
            withBlank.selectHasher(1000L).bucketKey("user", "u1", 1L),
        )
        assertThrows(IllegalArgumentException::class.java) {
            ProductionAvatarRateLimitSettings.parse(
                policy = policy,
                dedicatedSecret = "   ",
                dedicatedSwitchAt = "2030-03-15T12:00:00Z",
                fallbackSecret = secretA,
            )
        }
    }

    @Test
    fun `production producer builds MongoAvatarChangeRateLimiter with defaults and validates inputs`() {
        val producer = ProductionAvatarRateLimiterProducer()
        val client =
            com.mongodb.client.MongoClients
                .create("mongodb://127.0.0.1:27017")
        try {
            val limiter =
                producer.avatarChangeRateLimiter(
                    mongoClientProvider = jakarta.inject.Provider { client },
                    databaseName = "api_quarkus_unit",
                    dedicatedSecret = java.util.Optional.empty(),
                    dedicatedNextSecret = java.util.Optional.empty(),
                    dedicatedSwitchAt = java.util.Optional.empty(),
                    fallbackSecret = java.util.Optional.of(secretA),
                    fallbackNextSecret = java.util.Optional.empty(),
                    fallbackSwitchAt = java.util.Optional.empty(),
                    userMaxAttempts = 10,
                    userWindowSeconds = 900L,
                    originMaxAttempts = 40,
                    originWindowSeconds = 900L,
                )
            org.junit.jupiter.api.Assertions
                .assertTrue(limiter is MongoAvatarChangeRateLimiter)

            assertThrows(IllegalArgumentException::class.java) {
                producer.avatarChangeRateLimiter(
                    mongoClientProvider = jakarta.inject.Provider { client },
                    databaseName = "api_quarkus_unit",
                    dedicatedSecret = java.util.Optional.empty(),
                    dedicatedNextSecret = java.util.Optional.empty(),
                    dedicatedSwitchAt = java.util.Optional.empty(),
                    fallbackSecret = java.util.Optional.empty(),
                    fallbackNextSecret = java.util.Optional.empty(),
                    fallbackSwitchAt = java.util.Optional.empty(),
                    userMaxAttempts = 10,
                    userWindowSeconds = 900L,
                    originMaxAttempts = 40,
                    originWindowSeconds = 900L,
                )
            }

            assertThrows(IllegalArgumentException::class.java) {
                producer.avatarChangeRateLimiter(
                    mongoClientProvider = jakarta.inject.Provider { client },
                    databaseName = "api_quarkus_unit",
                    dedicatedSecret = java.util.Optional.of(secretC),
                    dedicatedNextSecret = java.util.Optional.empty(),
                    dedicatedSwitchAt = java.util.Optional.empty(),
                    fallbackSecret = java.util.Optional.empty(),
                    fallbackNextSecret = java.util.Optional.empty(),
                    fallbackSwitchAt = java.util.Optional.empty(),
                    userMaxAttempts = 0,
                    userWindowSeconds = 900L,
                    originMaxAttempts = 40,
                    originWindowSeconds = 900L,
                )
            }
        } finally {
            client.close()
        }
    }
}
