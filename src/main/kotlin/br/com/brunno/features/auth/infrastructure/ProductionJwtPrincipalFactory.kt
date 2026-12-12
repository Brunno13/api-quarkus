package br.com.brunno.features.auth.infrastructure

import io.quarkus.arc.profile.IfBuildProfile
import io.quarkus.runtime.Startup
import io.smallrye.jwt.algorithm.SignatureAlgorithm
import io.smallrye.jwt.auth.principal.DefaultJWTCallerPrincipal
import io.smallrye.jwt.auth.principal.DefaultJWTTokenParser
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import io.smallrye.jwt.auth.principal.JWTCallerPrincipalFactory
import jakarta.annotation.Priority
import jakarta.enterprise.inject.Alternative
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.jose4j.keys.resolvers.VerificationKeyResolver
import org.jose4j.lang.UnresolvableKeyException
import java.util.Optional

/** Keep SmallRye signature and claim validation, requiring a known kid even with just one key. */
@Singleton
@Startup
@Alternative
@Priority(1)
@IfBuildProfile("prod")
class ProductionJwtPrincipalFactory
    @Inject
    constructor(
        issuer: Rs256TokenIssuer,
        @ConfigProperty(name = "mp.jwt.verify.clock.skew")
        private val configuredSkew: Optional<Int> = Optional.empty(),
    ) : JWTCallerPrincipalFactory() {
        private val policy = issuer.policy
        private val parser = RotatingKeyParser(issuer.verificationKeys)

        init {
            require(configuredSkew.orElse(0) >= 0) { "JWT verification clock skew must be non-negative" }
        }

        override fun parse(
            token: String,
            authContextInfo: JWTAuthContextInfo,
        ): JWTCallerPrincipal {
            // Keep a signed-only context: a direct key or decryption key would change the parser path.
            val verification =
                JWTAuthContextInfo().apply {
                    issuedBy = policy.issuer
                    expectedAudience = setOf(policy.audience)
                    signatureAlgorithm = setOf(SignatureAlgorithm.RS256)
                    isRelaxVerificationKeyValidation = false
                    tokenKeyId = authContextInfo.tokenKeyId
                    isVerifyCertificateThumbprint = authContextInfo.isVerifyCertificateThumbprint
                    // SmallRye JWT 4.6.4 leaves the context default in place for an explicit zero.
                    clockSkew = configuredSkew.orElse(authContextInfo.clockSkew)
                    requiredClaims = authContextInfo.requiredClaims
                    tokenAge = authContextInfo.tokenAge
                    maxTimeToLiveSecs = authContextInfo.maxTimeToLiveSecs
                }
            val verified = parser.parse(token, verification)
            return DefaultJWTCallerPrincipal(verified.joseObjects.first().getHeader("typ"), verified.jwtClaims)
        }

        private class RotatingKeyParser(
            private val keys: RsaVerificationKeys,
        ) : DefaultJWTTokenParser() {
            override fun getVerificationKeyResolver(context: JWTAuthContextInfo): VerificationKeyResolver =
                VerificationKeyResolver { signature, _ ->
                    // The local SPKI PEM keys do not carry an X.509 certificate to validate.
                    if (context.isVerifyCertificateThumbprint) {
                        throw UnresolvableKeyException("Certificate thumbprint verification requires certificate keys")
                    }
                    val id = signature.headers.getObjectHeaderValue("kid") as? String
                    val requiredId = context.tokenKeyId
                    id
                        ?.takeIf { requiredId == null || it == requiredId }
                        ?.let(keys::get)
                        ?: throw UnresolvableKeyException("Missing or disallowed JWT key ID")
                }
        }
    }
