package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRole
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import java.util.Optional
import java.util.UUID

class ExternalRsaJwtIssuerFactoryTest {
    private val factory = ExternalRsaJwtIssuerFactory()
    private val policy = JwtTokenPolicy("api-quarkus", "backend")
    private val sessionId = UUID.randomUUID()

    @Test
    fun `matching external private and public keys issue verifiable RS256 JWT`(
        @TempDir dir: Path,
    ) {
        val pair = generateKeys()
        val issuer = factory.create(writePrivate(dir, pair), writePublic(dir, pair), policy)
        val token = issuer.issue(user, sessionId).accessToken
        val parts = token.split('.')
        val verifier =
            Signature.getInstance("SHA256withRSA").apply {
                initVerify(pair.public)
                update("${parts[0]}.${parts[1]}".toByteArray(StandardCharsets.US_ASCII))
            }

        assertEquals(3, parts.size)
        assertTrue(verifier.verify(Base64.getUrlDecoder().decode(parts[2])))
        assertEquals(900L, issuer.issue(user, sessionId).expiresInSeconds)
    }

    @Test
    fun `mismatched signing and verification key files are rejected`(
        @TempDir dir: Path,
    ) {
        val first = generateKeys()
        val second = generateKeys()
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, first), writePublic(dir, second), policy)
            }
        assertEquals("JWT signing and verification keys do not match", error.message)
    }

    @Test
    fun `missing private key fails closed`(
        @TempDir dir: Path,
    ) {
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(dir.resolve("absent.pem"), writePublic(dir, generateKeys()), policy)
            }
        assertEquals("RSA private key file is missing", error.message)
    }

    @Test
    fun `missing verification public key fails closed`(
        @TempDir dir: Path,
    ) {
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), dir.resolve("absent.pem"), policy)
            }
        assertEquals("JWT verification public key file is missing", error.message)
    }

    @Test
    fun `malformed public key is rejected without disclosing PEM content`(
        @TempDir dir: Path,
    ) {
        val marker = "PRIVATE_MARKER_DO_NOT_ECHO"
        val file = dir.resolve("invalid-public.pem")
        Files.writeString(file, "-----BEGIN PUBLIC KEY-----\n$marker\n-----END PUBLIC KEY-----\n")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), file, policy)
            }
        assertFalse(error.message.orEmpty().contains(marker))
    }

    @Test
    fun `empty verification public key file is rejected`(
        @TempDir dir: Path,
    ) {
        val path = dir.resolve("empty-public.pem")
        Files.writeString(path, "", StandardCharsets.US_ASCII)
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), path, policy)
            }
        assertEquals("JWT verification public key file size is invalid", error.message)
    }

    @Test
    fun `invalid base64 in verification public key is rejected`(
        @TempDir dir: Path,
    ) {
        val path = dir.resolve("invalid-base64-public.pem")
        Files.writeString(path, "-----BEGIN PUBLIC KEY-----\nA\n-----END PUBLIC KEY-----\n")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), path, policy)
            }
        assertEquals("Invalid JWT verification public key encoding", error.message)
    }

    @Test
    fun `invalid DER in verification public key is rejected`(
        @TempDir dir: Path,
    ) {
        val path = dir.resolve("invalid-der-public.pem")
        Files.writeString(path, "-----BEGIN PUBLIC KEY-----\nAA==\n-----END PUBLIC KEY-----\n")
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), path, policy)
            }
        assertEquals("Invalid RSA X.509 verification public key", error.message)
    }

    @Test
    fun `undersized verification public key is rejected`(
        @TempDir dir: Path,
    ) {
        val error =
            assertThrows(IllegalArgumentException::class.java) {
                factory.create(writePrivate(dir, generateKeys()), writePublic(dir, generateKeys(1024)), policy)
            }
        assertEquals("JWT verification RSA key must be at least 2048 bits", error.message)
    }

    @Test
    fun `production loads absolute paths and file URIs with an optional secondary key`(
        @TempDir dir: Path,
    ) {
        val pair = generateKeys()
        val privatePath = Optional.of(writePrivate(dir, pair).toUri().toString())
        val publicPath = writePublic(dir, pair).toString()
        val secondary = writePublic(Files.createDirectory(dir.resolve("next")), generateKeys())
        val producer = ProductionTokenIssuerProducer()

        fun load(location: String?) =
            producer.tokenIssuer(privatePath, publicPath, "api-quarkus", "backend", Optional.ofNullable(location), 900)

        val initial = load(null)
        val staged = load(secondary.toUri().toString())
        assertEquals(initial.verificationKeys.activeId, staged.verificationKeys.activeId)
        assertEquals("backend", staged.policy.audience)
        for (invalid in listOf(publicPath, "relative.pem", dir.resolve("missing.pem").toString())) {
            assertThrows(IllegalArgumentException::class.java) { load(invalid) }
        }
        assertThrows(IllegalStateException::class.java) {
            producer.tokenIssuer(Optional.empty(), publicPath, "api-quarkus", "backend", Optional.empty(), 900)
        }
    }

    @Test
    fun `secondary key must be strong and cannot replace a mismatched active key`(
        @TempDir dir: Path,
    ) {
        val pair = generateKeys()
        val signing = writePrivate(dir, pair)
        val active = writePublic(dir, pair)
        val nextDir = Files.createDirectory(dir.resolve("next"))
        val weak = writePublic(nextDir, generateKeys(1024))
        assertThrows(IllegalArgumentException::class.java) {
            factory.create(signing, active, policy, weak)
        }
        val unrelated = writePublic(nextDir, generateKeys())
        assertThrows(IllegalArgumentException::class.java) {
            factory.create(signing, unrelated, policy, active)
        }
    }

    @Test
    fun `production requires exactly one nonblank audience`() {
        for (invalid in listOf("", " ", " backend", "backend ", "backend,other")) {
            assertThrows(IllegalArgumentException::class.java) { JwtTokenPolicy("api-quarkus", invalid) }
        }
    }

    private fun writePrivate(
        dir: Path,
        keys: KeyPair,
    ): Path =
        writePem(
            dir.resolve("signing.pem"),
            "PRIVATE KEY",
            keys.private.encoded,
        )

    private fun writePublic(
        dir: Path,
        keys: KeyPair,
    ): Path =
        writePem(
            dir.resolve("verification.pem"),
            "PUBLIC KEY",
            keys.public.encoded,
        )

    private fun writePem(
        path: Path,
        label: String,
        keyBytes: ByteArray,
    ): Path {
        val encoded =
            Base64
                .getMimeEncoder(64, "\n".toByteArray(StandardCharsets.US_ASCII))
                .encodeToString(keyBytes)
        Files.writeString(
            path,
            "-----BEGIN $label-----\n$encoded\n-----END $label-----\n",
            StandardCharsets.US_ASCII,
        )
        return path
    }

    private fun generateKeys(bits: Int = 2048): KeyPair {
        val generator = KeyPairGenerator.getInstance("RSA")
        generator.initialize(bits)
        return generator.generateKeyPair()
    }

    private val user =
        User(
            UUID.fromString("00000000-0000-0000-0000-000000000234"),
            "Example User",
            "user@example.com",
            setOf(UserRole.USER),
        )
}
