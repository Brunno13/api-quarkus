package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.canonicalSessionUuid
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.AuthenticationFailedException
import io.quarkus.security.identity.AuthenticationRequestContext
import io.quarkus.security.identity.SecurityIdentity
import io.quarkus.security.identity.SecurityIdentityAugmentor
import io.smallrye.mutiny.Uni
import io.vertx.ext.web.RoutingContext
import jakarta.enterprise.context.ApplicationScoped
import jakarta.inject.Inject
import org.eclipse.microprofile.jwt.JsonWebToken
import org.jboss.logging.Logger
import java.time.Clock
import java.util.UUID

/**
 * Centralized active-session enforcement (AQK-26).
 *
 * Runs inside Quarkus Security immediately after JWT authentication and
 * strictly before `@Authenticated`, `@RolesAllowed` (RBAC), multipart body
 * parsing and any resource method. Every current and future protected endpoint
 * inherits this check automatically without coupling feature packages to
 * `features.auth`.
 *
 * Uses a lightweight MongoDB projection (no `usedTokenHashes`, no in-memory
 * cache) and fails closed on storage errors.
 *
 * Controlled exception: `POST /auth/logout` and self-revocation
 * `DELETE /auth/sessions/{currentSid}` pass through so the resource can verify
 * ownership and ensure revocation is persisted before returning 204.
 */
@ApplicationScoped
@IfBuildProperty(
    name = "app.auth.sessions.enabled",
    stringValue = "true",
)
class ActiveSessionIdentityAugmentor
    @Inject
    constructor(
        private val sessions: AuthSessionRepository,
        private val clock: Clock,
    ) : SecurityIdentityAugmentor {
        override fun augment(
            identity: SecurityIdentity,
            context: AuthenticationRequestContext,
        ): Uni<SecurityIdentity> {
            if (identity.isAnonymous) {
                return Uni.createFrom().item(identity)
            }
            return context.runBlocking { validate(identity) }
        }

        internal fun validate(identity: SecurityIdentity): SecurityIdentity {
            val routingContext = identity.getAttribute<RoutingContext>(ROUTING_CONTEXT_ATTR)
            if (!isPublicRoute(routingContext)) {
                val principal = identity.principal as? JsonWebToken
                val subject = principal?.subject?.let(::canonicalSessionUuid)
                val sessionId = (principal?.getClaim<Any?>(SID_CLAIM) as? String)?.let(::canonicalSessionUuid)
                if (subject == null || sessionId == null) {
                    failSessionRevoked(routingContext)
                }
                if (!isIdempotentSelfRevocation(routingContext, sessionId)) {
                    ensureSessionActive(routingContext, subject, sessionId)
                }
            }
            return identity
        }

        private fun ensureSessionActive(
            routingContext: RoutingContext?,
            subject: UUID,
            sessionId: UUID,
        ) {
            val active =
                try {
                    val state = sessions.findStateById(sessionId)
                    state != null && state.userId == subject && state.isActiveAt(clock.instant())
                } catch (_: Exception) {
                    log.error("Active session check failed")
                    abortInternalError(routingContext)
                    throw AuthenticationFailedException("Session processing failed")
                }

            if (!active) {
                failSessionRevoked(routingContext)
            }
        }

        private fun failSessionRevoked(routingContext: RoutingContext?): Nothing {
            abortSessionRevoked(routingContext)
            throw AuthenticationFailedException(SESSION_REVOKED_DETAIL)
        }

        private fun isPublicRoute(routingContext: RoutingContext?): Boolean {
            if (routingContext == null) return false
            val method = routingContext.request().method().name()
            val path = normalizedPath(routingContext)
            return method == "OPTIONS" ||
                (method == "POST" && (path == "/auth/login" || path == "/auth/refresh")) ||
                (
                    method == "GET" &&
                        (
                            path == "/status" ||
                                path == "/q/openapi" ||
                                path == "/q/health" ||
                                path.startsWith("/q/health/")
                        )
                )
        }

        private fun isIdempotentSelfRevocation(
            routingContext: RoutingContext?,
            currentSessionId: UUID,
        ): Boolean {
            if (routingContext == null) return false
            val method = routingContext.request().method().name()
            val path = normalizedPath(routingContext)
            val isLogout = method == "POST" && path == "/auth/logout"
            val isSelfDelete =
                method == "DELETE" &&
                    path.startsWith(SESSIONS_PATH_PREFIX) &&
                    path.removePrefix(SESSIONS_PATH_PREFIX).let { rawId ->
                        !rawId.contains('/') && canonicalSessionUuid(rawId) == currentSessionId
                    }
            return isLogout || isSelfDelete
        }

        private fun normalizedPath(routingContext: RoutingContext): String =
            routingContext
                .normalizedPath()
                .trimEnd('/')
                .ifEmpty { "/" }

        private fun abortSessionRevoked(routingContext: RoutingContext?) {
            val response = routingContext?.response() ?: return
            if (response.ended()) return
            response
                .setStatusCode(HTTP_UNAUTHORIZED)
                .putHeader("Content-Type", "application/json")
                .putHeader("WWW-Authenticate", WWW_AUTH_INVALID_TOKEN)
                .putHeader("Cache-Control", NO_STORE)
                .putHeader("Pragma", NO_CACHE)
                .end(SESSION_REVOKED_JSON)
        }

        private fun abortInternalError(routingContext: RoutingContext?) {
            val response = routingContext?.response() ?: return
            if (response.ended()) return
            response
                .setStatusCode(HTTP_INTERNAL_ERROR)
                .putHeader("Content-Type", "application/json")
                .putHeader("Cache-Control", NO_STORE)
                .putHeader("Pragma", NO_CACHE)
                .end(INTERNAL_ERROR_JSON)
        }

        private companion object {
            val log: Logger = Logger.getLogger(ActiveSessionIdentityAugmentor::class.java)
            const val ROUTING_CONTEXT_ATTR = "io.vertx.ext.web.RoutingContext"
            const val SID_CLAIM = "sid"
            const val SESSIONS_PATH_PREFIX = "/auth/sessions/"
            const val HTTP_UNAUTHORIZED = 401
            const val HTTP_INTERNAL_ERROR = 500
            const val SESSION_REVOKED_DETAIL = "Session is no longer active"
            const val WWW_AUTH_INVALID_TOKEN = "Bearer error=\"invalid_token\""
            const val NO_STORE = "no-store"
            const val NO_CACHE = "no-cache"
            const val SESSION_REVOKED_JSON =
                """{"title":"Unauthorized","status":401,"code":"SESSION_REVOKED","detail":"Session is no longer active"}"""
            const val INTERNAL_ERROR_JSON =
                """{"title":"Internal Server Error","status":500,"detail":"Session processing failed"}"""
        }
    }
