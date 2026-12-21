package br.com.brunno.features.users.infrastructure

import org.junit.jupiter.api.Assertions.assertDoesNotThrow
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class S3AvatarStorageSettingsTest {
    private val complete =
        S3AvatarStorageSettings(
            enabled = true,
            endpoint = "http://192.168.31.215:3900",
            region = "us-east-1",
            bucket = "api-quarkus-hml",
            pathStyleAccess = true,
            prefix = "avatars/",
            accessKeyId = "test-access-key",
            secretAccessKey = "test-secret-key",
        )

    @Test
    fun `complete enabled settings pass validation`() {
        assertDoesNotThrow { S3AvatarStorageSettings.requireComplete(complete) }
    }

    @Test
    fun `disabled settings pass without credentials`() {
        val disabled =
            complete.copy(
                enabled = false,
                endpoint = null,
                region = null,
                bucket = null,
                accessKeyId = null,
                secretAccessKey = null,
            )

        assertDoesNotThrow { S3AvatarStorageSettings.requireComplete(disabled) }
    }

    @Test
    fun `missing credentials fail closed when enabled`() {
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(accessKeyId = null))
        }
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(secretAccessKey = ""))
        }
    }

    @Test
    fun `missing endpoint or bucket fails closed when enabled`() {
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(endpoint = null))
        }
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(bucket = " "))
        }
    }

    @Test
    fun `non-http endpoint and prefix without trailing slash are rejected`() {
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(endpoint = "ftp://example.test"))
        }
        assertThrows(IllegalStateException::class.java) {
            S3AvatarStorageSettings.requireComplete(complete.copy(prefix = "avatars"))
        }
    }
}
