package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.IssuedAccessToken
import br.com.brunno.features.auth.application.TokenIssuer
import br.com.brunno.features.users.domain.User
import io.smallrye.jwt.algorithm.SignatureAlgorithm
import io.smallrye.jwt.build.Jwt
import java.security.interfaces.RSAPrivateKey
import java.time.Clock
import java.util.UUID

class JwtTokenPolicy(
    val issuer: String,
    val audience: String,
    val ttlSeconds: Long = 900,
) {
    init {
        require(issuer.isNotBlank() && issuer == issuer.trim()) { "Invalid JWT issuer" }
        require(audience.isNotBlank() && audience == audience.trim() && ',' !in audience) {
            "Configure one JWT audience"
        }
        require(ttlSeconds in 1..MAX_TTL_SECONDS) {
            "Access token lifetime must be between 1 and $MAX_TTL_SECONDS seconds"
        }
    }

    companion object {
        const val MAX_TTL_SECONDS = 3600L
    }
}

/** Only the active private key is available for signing. */
class Rs256TokenIssuer internal constructor(
    private val signingKey: RSAPrivateKey,
    internal val policy: JwtTokenPolicy,
    internal val verificationKeys: RsaVerificationKeys,
    private val clock: Clock,
) : TokenIssuer {
    init {
        require(signingKey.modulus.bitLength() >= 2048) {
            "RSA signing key must be at least 2048 bits"
        }
    }

    override fun issue(
        user: User,
        sessionId: UUID,
    ): IssuedAccessToken = issue(user, sessionId, policy.ttlSeconds)

    override fun issue(
        user: User,
        sessionId: UUID,
        ttlSeconds: Long,
    ): IssuedAccessToken {
        require(ttlSeconds in 1..JwtTokenPolicy.MAX_TTL_SECONDS) {
            "Access token lifetime must be between 1 and ${JwtTokenPolicy.MAX_TTL_SECONDS} seconds"
        }
        val issuedAt = clock.instant().epochSecond
        val expiresAt = Math.addExact(issuedAt, ttlSeconds)

        val signedToken =
            Jwt
                .claims()
                .issuer(policy.issuer)
                .audience(policy.audience)
                .subject(user.id.toString())
                .upn(user.email)
                .groups(user.roles.map { it.name }.toSet())
                .claim("sid", sessionId.toString())
                .claim("iat", issuedAt)
                .claim("exp", expiresAt)
                .jws()
                .algorithm(SignatureAlgorithm.RS256)
                .keyId(verificationKeys.activeId)
                .sign(signingKey)

        return IssuedAccessToken(signedToken, ttlSeconds)
    }
}
