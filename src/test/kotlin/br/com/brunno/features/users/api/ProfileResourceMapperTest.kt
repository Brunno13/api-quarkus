package br.com.brunno.features.users.api

import br.com.brunno.features.users.application.AvatarChangeRateLimitAdmissionService
import br.com.brunno.features.users.application.AvatarChangeRateLimitDecision
import br.com.brunno.features.users.application.AvatarChangeRateLimiter
import br.com.brunno.features.users.application.AvatarRateLimitExceededException
import br.com.brunno.features.users.application.AvatarRateLimitUnavailableException
import br.com.brunno.features.users.application.GetMyAvatarUseCase
import br.com.brunno.features.users.application.GetMyProfileUseCase
import br.com.brunno.features.users.application.InvalidAvatarException
import br.com.brunno.features.users.application.InvalidProfileAccessTokenException
import br.com.brunno.features.users.application.InvalidProfileNameException
import br.com.brunno.features.users.application.ProfileAvatarNotFoundException
import br.com.brunno.features.users.application.ProfileConflictException
import br.com.brunno.features.users.application.ProfileUserNotFoundException
import br.com.brunno.features.users.application.RemoveMyAvatarUseCase
import br.com.brunno.features.users.application.ReplaceMyAvatarUseCase
import br.com.brunno.features.users.application.UpdateMyProfileNameUseCase
import br.com.brunno.features.users.domain.AvatarStorageException
import br.com.brunno.features.users.domain.AvatarStorageUnavailableException
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.support.InMemoryAvatarStorage
import br.com.brunno.support.TestProfileUserRepository
import io.quarkus.security.ForbiddenException
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.runtime.QuarkusSecurityIdentity
import io.vertx.core.http.HttpServerResponse
import io.vertx.ext.web.RoutingContext
import jakarta.ws.rs.WebApplicationException
import jakarta.ws.rs.core.Response
import org.jboss.resteasy.reactive.server.core.multipart.MultiPartParserDefinition
import org.jboss.resteasy.reactive.server.core.multipart.MultipartParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.UUID
import java.util.logging.Handler
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

class ProfileResourceMapperTest {
    @Test
    fun `profileError maps all client and server status codes deterministically`() {
        val resource = newResource()

        assertStatus(resource, InvalidAvatarException("bad"), 400, "Invalid avatar image")
        assertStatus(resource, InvalidProfileNameException(), 400, "Invalid profile name")
        assertStatus(resource, WebApplicationException(400), 400, "Invalid profile request")
        assertStatus(
            resource,
            IOException("Connection terminated parsing multipart request"),
            400,
            "Invalid profile request",
        )
        assertStatus(
            resource,
            IOException("Connection terminated reading multipart data"),
            400,
            "Invalid profile request",
        )
        assertStatus(
            resource,
            RuntimeException(MultipartParser.MalformedMessageException()),
            400,
            "Invalid profile request",
        )
        assertEquals(
            413,
            resource.profileError(RuntimeException(MultiPartParserDefinition.FileTooLargeException())).status,
        )
        assertStatus(resource, InvalidProfileAccessTokenException(), 401, "Invalid access token")
        assertEquals(401, resource.profileError(UnauthorizedException()).status)
        assertEquals(403, resource.profileError(ForbiddenException()).status)
        assertStatus(resource, ProfileUserNotFoundException(), 404, "User not found")
        assertStatus(resource, ProfileAvatarNotFoundException(), 404, "Avatar not found")
        assertStatus(resource, WebApplicationException(405), 405, "HTTP method is not allowed")
        assertStatus(resource, WebApplicationException(406), 406, "Requested response media type is not supported")
        assertStatus(resource, ProfileConflictException(), 409, "Profile was modified concurrently")
        assertEquals(413, resource.profileError(WebApplicationException(413)).status)
        assertStatus(resource, WebApplicationException(415), 415, "Request media type is not supported")

        val tooMany = resource.profileError(AvatarRateLimitExceededException(90L))
        assertEquals(429, tooMany.status)
        assertEquals("90", tooMany.getHeaderString("Retry-After"))

        assertStatus(resource, AvatarStorageUnavailableException(), 503, "Avatar storage is unavailable")
        assertStatus(resource, AvatarStorageException(IOException("internal")), 500, "Profile processing failed")
        assertStatus(
            resource,
            AvatarRateLimitUnavailableException(RuntimeException("db")),
            500,
            "Profile processing failed",
        )
        assertStatus(resource, WebApplicationException(502), 500, "Profile processing failed")
        // Non-multipart IOException must remain 500, never misclassified as 400.
        assertStatus(resource, IOException("disk full on /var/lib/secret"), 500, "Profile processing failed")
    }

    @Test
    fun `profileError logs only safe exception metadata without leaking secrets`() {
        val resource = newResource()
        val secretMarker = "super-secret-internal-token-12345"
        val messages =
            captureProfileLogs {
                resource.profileError(IllegalStateException(secretMarker))
                resource.profileError(AvatarStorageException(IOException(secretMarker)))
            }

        assertTrue(messages.any { it.contains("Profile processing failed (exception=IllegalStateException)") })
        assertTrue(messages.any { it.contains("Avatar storage failed (cause=IOException)") })
        assertFalse(messages.any { it.contains(secretMarker) })
    }

    private fun assertStatus(
        resource: ProfileResource,
        failure: Exception,
        expectedStatus: Int,
        expectedDetail: String,
    ) {
        val response = resource.profileError(failure)
        assertEquals(expectedStatus, response.status)
        val body = response.entity as ApiErrorResponse
        assertEquals(expectedStatus, body.status)
        assertEquals(expectedDetail, body.detail)
    }

    private fun captureProfileLogs(block: () -> Unit): List<String> {
        val logger = Logger.getLogger(ProfileResource::class.java.name)
        val records = mutableListOf<String>()
        val handler =
            object : Handler() {
                override fun publish(record: LogRecord) {
                    records.add(record.message.orEmpty())
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        handler.level = Level.ALL
        logger.addHandler(handler)
        try {
            block()
        } finally {
            logger.removeHandler(handler)
        }
        return records
    }

    private fun newResource(): ProfileResource {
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
                if (method.name == "ended") false else null
            } as HttpServerResponse
        resource.routingContext =
            Proxy.newProxyInstance(
                RoutingContext::class.java.classLoader,
                arrayOf(RoutingContext::class.java),
            ) { _, method, _ ->
                if (method.name == "response") httpResponse else null
            } as RoutingContext
        return resource
    }
}
