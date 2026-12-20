package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserRole
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo
import io.smallrye.jwt.auth.principal.ParseException
import io.smallrye.jwt.build.Jwt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.Optional
import java.util.UUID

class ProductionJwtPrincipalFactoryTest {
    private val policy = JwtTokenPolicy("test-issuer", "test-api")
    private val user = User(UUID.randomUUID(), "Admin", "admin@example.test", setOf(UserRole.ADMIN))
    private val context = JWTAuthContextInfo()
    private val sessionId = UUID.randomUUID()

    @Test
    fun `repeated use and a later login preserve the original roles and expiration`() {
        val initial = issuer(first)
        val original = initial.issue(user, sessionId).accessToken
        val verifier = ProductionJwtPrincipalFactory(initial)
        val before = verifier.parse(original, context)
        val updated = user.copy(roles = setOf(UserRole.USER))
        val later = verifier.parse(initial.issue(updated, sessionId).accessToken, context)

        assertEquals(setOf("USER"), later.groups)
        assertEquals(before.subject, later.subject)
        val after = verifier.parse(original, context)
        assertEquals(setOf("ADMIN"), after.groups)
        assertEquals(before.issuedAtTime, after.issuedAtTime)
        assertEquals(before.expirationTime, after.expirationTime)
    }

    @Test
    fun `a shorter issuance lifetime does not invalidate an older token or extend a new one`() {
        val issuedAt = Instant.now().minusSeconds(120)
        val clock = Clock.fixed(issuedAt, ZoneOffset.UTC)
        val earlier = issuer(first, clock = clock).issue(user, sessionId)
        val current = issuer(first, clock = clock, ttlSeconds = 30)
        val verifier = ProductionJwtPrincipalFactory(current)

        val previous = verifier.parse(earlier.accessToken, context)
        assertEquals(issuedAt.epochSecond + policy.ttlSeconds, previous.expirationTime)
        val shorter = current.issue(user, sessionId)
        assertEquals(30L, shorter.expiresInSeconds)
        assertThrows(ParseException::class.java) { verifier.parse(shorter.accessToken, context) }
    }

    @Test
    fun `verification tolerance leaves the signed expiration and advertised lifetime unchanged`() {
        val issuedAt = Instant.now().minusSeconds(120)
        val active = issuer(first, clock = Clock.fixed(issuedAt, ZoneOffset.UTC), ttlSeconds = 90)
        val issued = active.issue(user, sessionId)
        val strict = ProductionJwtPrincipalFactory(active, Optional.of(0))
        val tolerant = ProductionJwtPrincipalFactory(active, Optional.of(120))
        val fallback = ProductionJwtPrincipalFactory(active)
        val defaultContext = JWTAuthContextInfo().apply { clockSkew = 120 }
        val zeroContext = JWTAuthContextInfo().apply { clockSkew = 0 }

        assertThrows(ParseException::class.java) { strict.parse(issued.accessToken, defaultContext) }
        assertThrows(ParseException::class.java) { fallback.parse(issued.accessToken, zeroContext) }
        val accepted = tolerant.parse(issued.accessToken, zeroContext)
        assertEquals(90L, issued.expiresInSeconds)
        assertEquals(issuedAt.epochSecond + issued.expiresInSeconds, accepted.expirationTime)
        assertEquals(accepted.expirationTime, fallback.parse(issued.accessToken, defaultContext).expirationTime)
    }

    @Test
    fun `negative clock skew fails when creating the production verifier`() {
        assertThrows(IllegalArgumentException::class.java) {
            ProductionJwtPrincipalFactory(issuer(first), Optional.of(-1))
        }
    }

    @Test
    fun `rolling restart accepts both generations until the previous public key is retired`() {
        val initial = issuer(first)
        val staged = issuer(first, second)
        val switched = issuer(second, first)
        val retired = issuer(second)
        val oldToken = initial.issue(user, sessionId).accessToken
        val newToken = switched.issue(user, sessionId).accessToken

        for (instance in listOf(staged, switched)) {
            val verifier = ProductionJwtPrincipalFactory(instance)
            for (token in listOf(oldToken, newToken, oldToken)) {
                val principal = verifier.parse(token, context)
                assertEquals(user.id.toString(), principal.subject)
                assertEquals(setOf("ADMIN"), principal.groups)
                assertEquals(setOf(policy.audience), principal.audience)
            }
        }
        val finalVerifier = ProductionJwtPrincipalFactory(retired)
        assertThrows(ParseException::class.java) { finalVerifier.parse(oldToken, context) }
        assertEquals(user.email, finalVerifier.parse(newToken, context).name)
    }

    @Test
    fun `missing or unknown kid fails even with one trusted key`() {
        val verifier = ProductionJwtPrincipalFactory(issuer(first))
        for (id in listOf(null, "unknown")) {
            val token = signedToken(id)
            assertThrows(ParseException::class.java) { verifier.parse(token, context) }
        }
    }

    @Test
    fun `a known kid cannot select a different signing key or fall back to another one`() {
        val verifier = ProductionJwtPrincipalFactory(issuer(first, second))
        val token = signedToken(issuer(second).verificationKeys.activeId)
        assertThrows(ParseException::class.java) { verifier.parse(token, context) }
    }

    @Test
    fun `audience and issuer are required even with a correct signature and kid`() {
        val active = issuer(first)
        val verifier = ProductionJwtPrincipalFactory(active)
        val id = active.verificationKeys.activeId
        assertEquals("test-user", verifier.parse(signedToken(id), context).subject)
        for (token in listOf(
            signedToken(id, audience = null),
            signedToken(id, audience = "other-api"),
            signedToken(id, issuer = "other-issuer"),
        )) {
            assertThrows(ParseException::class.java) { verifier.parse(token, context) }
        }
    }

    @Test
    fun `configured kid restricts rotation keys without changing the other request contexts`() {
        val active = issuer(first, second)
        val verifier = ProductionJwtPrincipalFactory(active)
        val oldToken = active.issue(user, sessionId).accessToken
        val newToken = issuer(second, first).issue(user, sessionId).accessToken
        val pinned = JWTAuthContextInfo().apply { tokenKeyId = active.verificationKeys.activeId }

        assertEquals(user.id.toString(), verifier.parse(oldToken, pinned).subject)
        assertThrows(ParseException::class.java) { verifier.parse(newToken, pinned) }
        assertEquals(user.id.toString(), verifier.parse(newToken, context).subject)
    }

    @Test
    fun `certificate thumbprint requirement cannot silently fall back to a bare public key`() {
        val active = issuer(first)
        val verifier = ProductionJwtPrincipalFactory(active)
        val token = active.issue(user, sessionId).accessToken
        val certificateContext = JWTAuthContextInfo().apply { isVerifyCertificateThumbprint = true }

        assertThrows(ParseException::class.java) { verifier.parse(token, certificateContext) }
        assertEquals(user.id.toString(), verifier.parse(token, context).subject)
    }

    @Test
    fun `direct verification key does not bypass mandatory key ID selection`() {
        val verifier = ProductionJwtPrincipalFactory(issuer(first))
        val directKeyContext = JWTAuthContextInfo().apply { publicVerificationKey = first.public }

        assertThrows(ParseException::class.java) { verifier.parse(signedToken(null), directKeyContext) }
        assertThrows(ParseException::class.java) { verifier.parse(signedToken("unknown"), directKeyContext) }
    }

    @Test
    fun `configured required claims and lifetime limits remain enforced`() {
        val active = issuer(first)
        val verifier = ProductionJwtPrincipalFactory(active)
        val token = active.issue(user, sessionId).accessToken
        val requiredClaimContext = JWTAuthContextInfo().apply { requiredClaims = setOf("custom-required") }
        val lifetimeContext = JWTAuthContextInfo().apply { maxTimeToLiveSecs = 1L }

        assertThrows(ParseException::class.java) { verifier.parse(token, requiredClaimContext) }
        assertThrows(ParseException::class.java) { verifier.parse(token, lifetimeContext) }
        assertEquals(user.id.toString(), verifier.parse(token, context).subject)
    }

    @Test
    fun `transition keys cannot extend token expiration`() {
        val expired = issuer(first, clock = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC)).issue(user, sessionId)
        val verifier = ProductionJwtPrincipalFactory(issuer(second, first))
        assertThrows(ParseException::class.java) { verifier.parse(expired.accessToken, context) }
    }

    private fun issuer(
        active: KeyPair,
        secondary: KeyPair? = null,
        clock: Clock = Clock.systemUTC(),
        ttlSeconds: Long = policy.ttlSeconds,
    ) = Rs256TokenIssuer(
        active.private as RSAPrivateKey,
        JwtTokenPolicy(policy.issuer, policy.audience, ttlSeconds),
        RsaVerificationKeys(active.public as RSAPublicKey, secondary?.public as RSAPublicKey?),
        clock,
    )

    private fun signedToken(
        kid: String?,
        audience: String? = policy.audience,
        issuer: String = policy.issuer,
    ): String {
        val claims = Jwt.issuer(issuer).subject("test-user")
        if (audience != null) claims.audience(audience)
        val signature = claims.jws()
        if (kid != null) signature.keyId(kid)
        return signature.sign(first.private)
    }

    companion object {
        private val generator = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        private val first = generator.generateKeyPair()
        private val second = generator.generateKeyPair()
    }
}
