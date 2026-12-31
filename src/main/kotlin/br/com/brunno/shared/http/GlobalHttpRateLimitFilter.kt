package br.com.brunno.shared.http

import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.i18n.MessageKeys
import io.netty.util.NetUtil
import io.quarkus.security.identity.SecurityIdentity
import io.vertx.core.http.HttpServerRequest
import jakarta.annotation.Priority
import jakarta.ws.rs.Priorities
import jakarta.ws.rs.container.ContainerRequestContext
import jakarta.ws.rs.container.ContainerRequestFilter
import jakarta.ws.rs.container.PreMatching
import jakarta.ws.rs.container.ResourceInfo
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.HttpHeaders
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.Provider
import org.eclipse.microprofile.jwt.JsonWebToken
import org.jboss.logging.Logger
import java.net.InetAddress

/**
 * Stage 1 — Global default HTTP rate-limit filter (AQK-29).
 *
 * Annotated with `@PreMatching` so it runs after Quarkus proactive
 * authentication + AQK-26 `ActiveSessionIdentityAugmentor` (`401 SESSION_REVOKED`)
 * and **before** route matching, `@Authenticated`, `@RolesAllowed`, and
 * `@RequiresFeature`. This guarantees that every current and future route —
 * including anonymous floods against authenticated endpoints and `404` scans —
 * is protected automatically without manual wiring.
 */
@Provider
@PreMatching
@Priority(Priorities.AUTHENTICATION + GLOBAL_FILTER_PRIORITY_OFFSET)
class GlobalHttpRateLimitFilter(
    private val runtime: GlobalHttpRateLimitRuntime,
    private val identity: SecurityIdentity,
) : ContainerRequestFilter {
    @Context
    lateinit var httpRequest: HttpServerRequest

    override fun filter(requestContext: ContainerRequestContext) {
        if (!runtime.settings.enabled) return
        val method = requestContext.method.uppercase()
        val path = HttpRateLimitFilterSupport.normalizedPath(requestContext.uriInfo.path)
        if (!HttpRateLimitFilterSupport.isExcludedRoute(method, path)) {
            evaluateGlobal(method)?.let { requestContext.abortWith(it) }
        }
    }

    private fun evaluateGlobal(method: String): Response? {
        val clientIp = HttpRateLimitFilterSupport.resolveClientIp(httpRequest) ?: return internalError()
        val userId = HttpRateLimitFilterSupport.resolveUserId(identity)
        val readRequest = method == "GET" || method == "HEAD"
        val tier = if (readRequest) "read" else "write"
        val ipQuota = if (readRequest) runtime.settings.readPerIp else runtime.settings.writePerIp
        val userQuota = if (readRequest) runtime.settings.readPerUser else runtime.settings.writePerUser
        return HttpRateLimitFilterSupport.checkQuota(runtime.limiter, "$tier:ip", clientIp, ipQuota, method)
            ?: userId?.let {
                HttpRateLimitFilterSupport.checkQuota(runtime.limiter, "$tier:user", it, userQuota, method)
            }
    }

    private fun internalError(): Response = HttpRateLimitFilterSupport.internalErrorResponse()

    companion object {
        const val RATE_LIMIT_EXCEEDED_CODE = HttpRateLimitFilterSupport.RATE_LIMIT_EXCEEDED_CODE
    }
}

/**
 * Stage 2 — Post-matching filter enforcing optional strictly restrictive
 * `@RateLimit` annotations on resource classes and/or methods, always **in
 * addition** to [GlobalHttpRateLimitFilter].
 *
 * Class-level `@RateLimit` shares one bucket across every method of the class;
 * method-level `@RateLimit` uses its own per-method bucket.
 */
@Provider
@Priority(Priorities.AUTHORIZATION - OVERRIDE_FILTER_PRIORITY_OFFSET)
class RouteRateLimitOverrideFilter(
    private val runtime: GlobalHttpRateLimitRuntime,
    private val identity: SecurityIdentity,
) : ContainerRequestFilter {
    @Context
    lateinit var httpRequest: HttpServerRequest

    @Context
    lateinit var resourceInfo: ResourceInfo

    override fun filter(requestContext: ContainerRequestContext) {
        if (!runtime.settings.enabled) return
        val method = requestContext.method.uppercase()
        val path = HttpRateLimitFilterSupport.normalizedPath(requestContext.uriInfo.path)
        if (!HttpRateLimitFilterSupport.isExcludedRoute(method, path)) {
            evaluateOverrides(method)?.let { requestContext.abortWith(it) }
        }
    }

    private fun evaluateOverrides(method: String): Response? {
        val resourceClass = resourceInfo.resourceClass
        val resourceMethod = resourceInfo.resourceMethod
        val classLimit = resourceClass?.getAnnotation(RateLimit::class.java)
        val methodLimit = resourceMethod?.getAnnotation(RateLimit::class.java)
        val targets =
            buildList {
                val className = resourceClass?.name.orEmpty()
                if (methodLimit != null) add("method:$className#${resourceMethod.name.orEmpty()}" to methodLimit)
                if (classLimit != null) add("class:$className" to classLimit)
            }
        if (targets.isEmpty()) return null

        val clientIp = HttpRateLimitFilterSupport.resolveClientIp(httpRequest)
        val userId = HttpRateLimitFilterSupport.resolveUserId(identity)
        return if (clientIp == null) {
            HttpRateLimitFilterSupport.internalErrorResponse()
        } else {
            targets.firstNotNullOfOrNull { (targetId, annotation) ->
                evaluateTarget(targetId, annotation, clientIp, userId, method)
            }
        }
    }

    private fun evaluateTarget(
        targetId: String,
        annotation: RateLimit,
        clientIp: String,
        userId: String?,
        method: String,
    ): Response? {
        val quota =
            runCatching { HttpRateLimitQuota(annotation.maxRequests, annotation.windowSeconds) }
                .getOrNull()
        return if (quota == null) {
            HttpRateLimitFilterSupport.logInvalidOverride(method)
            HttpRateLimitFilterSupport.internalErrorResponse()
        } else {
            val ipScope = "override:ip:$targetId:${quota.maxRequests}:${quota.windowSeconds}"
            HttpRateLimitFilterSupport.checkQuota(runtime.limiter, ipScope, clientIp, quota, method)
                ?: userId?.let {
                    val userScope = "override:user:$targetId:${quota.maxRequests}:${quota.windowSeconds}"
                    HttpRateLimitFilterSupport.checkQuota(runtime.limiter, userScope, it, quota, method)
                }
        }
    }
}

internal object HttpRateLimitFilterSupport {
    const val RATE_LIMIT_EXCEEDED_CODE = "RATE_LIMIT_EXCEEDED"
    private val log: Logger = Logger.getLogger(GlobalHttpRateLimitFilter::class.java)
    private const val MAX_CLIENT_IP_LENGTH = 128
    private const val MAX_SUBJECT_LENGTH = 128
    private const val RETRY_AFTER_HEADER = "Retry-After"
    private const val PRIVATE_NO_STORE = "private, no-store"
    private const val PRAGMA_HEADER = "Pragma"
    private const val NO_CACHE = "no-cache"

    fun checkQuota(
        limiter: InMemoryHttpRateLimiter,
        scope: String,
        subject: String,
        quota: HttpRateLimitQuota,
        method: String,
    ): Response? =
        when (val decision = limiter.tryAcquire(scope, subject, quota)) {
            RateLimitDecision.Allowed -> {
                null
            }

            is RateLimitDecision.Rejected -> {
                log.warnf(
                    "Global HTTP rate limit exceeded (scope=%s, method=%s, saturated=%s)",
                    if (scope.startsWith("override:")) "override" else scope,
                    method,
                    decision.saturated,
                )
                tooManyRequestsResponse(decision.retryAfterSeconds)
            }
        }

    fun logInvalidOverride(method: String) {
        log.errorf("Invalid @RateLimit configuration detected (method=%s)", method)
    }

    fun resolveClientIp(httpRequest: HttpServerRequest): String? =
        httpRequest
            .remoteAddress()
            ?.hostAddress()
            ?.let(::canonicalizeIp)

    /**
     * Canonicalizes IPv4, IPv6 and IPv4-mapped IPv6 literals without performing
     * any DNS lookup so equivalent textual forms share the same rate-limit bucket.
     */
    fun canonicalizeIp(raw: String): String? {
        val trimmed = raw.trim().substringBefore('%')
        if (trimmed.isEmpty() || trimmed.length > MAX_CLIENT_IP_LENGTH) return null
        val bytes = NetUtil.createByteArrayFromIpAddressString(trimmed)
        return if (bytes != null) {
            InetAddress.getByAddress(bytes).hostAddress.lowercase()
        } else {
            trimmed.lowercase()
        }
    }

    fun resolveUserId(identity: SecurityIdentity): String? {
        if (identity.isAnonymous) return null
        val subject =
            (identity.principal as? JsonWebToken)?.subject?.trim()
                ?: identity.principal?.name?.trim()
        return subject?.takeIf { it.isNotEmpty() && it.length <= MAX_SUBJECT_LENGTH }
    }

    fun normalizedPath(rawPath: String): String {
        val prefixed = if (rawPath.startsWith('/')) rawPath else "/$rawPath"
        return if (prefixed.length > 1) prefixed.trimEnd('/') else prefixed
    }

    fun isExcludedRoute(
        method: String,
        path: String,
    ): Boolean =
        method == "OPTIONS" ||
            (
                (method == "GET" || method == "HEAD") &&
                    (path == "/status" || path == "/q/health" || path.startsWith("/q/health/"))
            )

    fun tooManyRequestsResponse(retryAfterSeconds: Long): Response =
        Response
            .status(Response.Status.TOO_MANY_REQUESTS)
            .header(RETRY_AFTER_HEADER, retryAfterSeconds.coerceAtLeast(1L).toString())
            .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
            .header(PRAGMA_HEADER, NO_CACHE)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(
                ApiErrorResponse.localized(
                    title = Response.Status.TOO_MANY_REQUESTS.reasonPhrase,
                    status = Response.Status.TOO_MANY_REQUESTS.statusCode,
                    detailKey = MessageKeys.ERROR_COMMON_RATE_LIMIT_EXCEEDED,
                    code = RATE_LIMIT_EXCEEDED_CODE,
                ),
            ).build()

    fun internalErrorResponse(): Response =
        Response
            .status(Response.Status.INTERNAL_SERVER_ERROR)
            .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
            .header(PRAGMA_HEADER, NO_CACHE)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(
                ApiErrorResponse.localized(
                    title = Response.Status.INTERNAL_SERVER_ERROR.reasonPhrase,
                    status = Response.Status.INTERNAL_SERVER_ERROR.statusCode,
                    detailKey = MessageKeys.ERROR_COMMON_INTERNAL,
                ),
            ).build()
}

private const val GLOBAL_FILTER_PRIORITY_OFFSET = 10
private const val OVERRIDE_FILTER_PRIORITY_OFFSET = 10
