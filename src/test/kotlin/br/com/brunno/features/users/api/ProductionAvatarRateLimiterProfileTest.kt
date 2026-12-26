package br.com.brunno.features.users.api

import br.com.brunno.features.users.application.AvatarChangeRateLimitAdmissionService
import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import br.com.brunno.features.users.application.AvatarRateLimitExceededException
import br.com.brunno.features.users.application.AvatarRateLimitUnavailableException
import br.com.brunno.features.users.application.GetMyAvatarUseCase
import br.com.brunno.features.users.application.GetMyProfileUseCase
import br.com.brunno.features.users.application.RemoveMyAvatarUseCase
import br.com.brunno.features.users.application.ReplaceMyAvatarUseCase
import br.com.brunno.features.users.application.UpdateMyProfileNameUseCase
import br.com.brunno.features.users.infrastructure.MongoAvatarChangeRateLimiter
import br.com.brunno.features.users.infrastructure.NonProductionAvatarChangeRateLimiter
import br.com.brunno.features.users.infrastructure.ProductionAvatarRateLimiterProducer
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.support.InMemoryAvatarStorage
import br.com.brunno.support.TestProfileUserRepository
import io.quarkus.arc.Arc
import io.quarkus.security.runtime.QuarkusSecurityIdentity
import io.quarkus.test.junit.QuarkusTest
import io.vertx.core.http.HttpServerRequest
import io.vertx.core.http.HttpServerResponse
import io.vertx.ext.web.RoutingContext
import jakarta.inject.Inject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.util.UUID

@QuarkusTest
class ProductionAvatarRateLimiterProfileTest {
    @Inject
    lateinit var limiter: AvatarChangeRateLimiter

    @Test
    fun `production Mongo avatar limiter is not active in the test profile`() {
        assertFalse(Arc.container().instance(ProductionAvatarRateLimiterProducer::class.java).isAvailable)
        assertFalse(limiter is MongoAvatarChangeRateLimiter)
        assertTrue(limiter is NonProductionAvatarChangeRateLimiter)
    }

    @Test
    fun `profileError maps AvatarRateLimitExceededException and AvatarRateLimitUnavailableException directly`() {
        val resource = newProfileResource(remoteAddressPresent = false)

        val tooMany = resource.profileError(AvatarRateLimitExceededException(321L))
        assertEquals(429, tooMany.status)
        assertEquals("321", tooMany.getHeaderString("Retry-After"))
        val tooManyBody = tooMany.entity as ApiErrorResponse
        assertEquals(429, tooManyBody.status)
        assertEquals("Too many avatar change attempts", tooManyBody.detail)

        val unavailable =
            resource.profileError(
                AvatarRateLimitUnavailableException(IllegalStateException("secret-mongo-uri")),
            )
        assertEquals(500, unavailable.status)
        val unavailableBody = unavailable.entity as ApiErrorResponse
        assertEquals(500, unavailableBody.status)
        assertEquals("Profile processing failed", unavailableBody.detail)
        assertFalse(unavailableBody.detail.contains("secret-mongo-uri"))
    }

    private fun newProfileResource(remoteAddressPresent: Boolean): ProfileResource {
        val repo = TestProfileUserRepository()
        val storage = InMemoryAvatarStorage()
        val limiter =
            object : AvatarChangeRateLimiter {
                override fun reserveAttempt(
                    userId: UUID,
                    clientIp: String,
                ): AvatarChangeRateLimitDecision = AvatarChangeRateLimitDecision.Allowed
            }
        val resource =
            ProfileResource(
                getProfileUseCase = GetMyProfileUseCase(repo),
                updateNameUseCase = UpdateMyProfileNameUseCase(repo),
                replaceAvatarUseCase = ReplaceMyAvatarUseCase(repo, storage, "avatars/"),
                getAvatarUseCase = GetMyAvatarUseCase(repo, storage),
                removeAvatarUseCase = RemoveMyAvatarUseCase(repo, storage),
                avatarRateLimitAdmissionService = AvatarChangeRateLimitAdmissionService(limiter),
                identity = QuarkusSecurityIdentity.builder().setAnonymous(true).build(),
            )
        val httpResponse =
            Proxy.newProxyInstance(
                HttpServerResponse::class.java.classLoader,
                arrayOf(HttpServerResponse::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "ended" -> false
                    else -> null
                }
            } as HttpServerResponse
        val httpRequest =
            Proxy.newProxyInstance(
                HttpServerRequest::class.java.classLoader,
                arrayOf(HttpServerRequest::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "remoteAddress" -> if (remoteAddressPresent) error("unused") else null
                    else -> null
                }
            } as HttpServerRequest
        resource.routingContext =
            Proxy.newProxyInstance(
                RoutingContext::class.java.classLoader,
                arrayOf(RoutingContext::class.java),
            ) { _, method, _ ->
                when (method.name) {
                    "response" -> httpResponse
                    "request" -> httpRequest
                    else -> null
                }
            } as RoutingContext
        return resource
    }
}
