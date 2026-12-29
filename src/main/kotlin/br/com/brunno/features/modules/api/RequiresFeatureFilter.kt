package br.com.brunno.features.modules.api

import br.com.brunno.shared.features.FeatureAccessDecision
import br.com.brunno.shared.features.FeatureAccessEvaluator
import br.com.brunno.shared.features.RequiresFeature
import br.com.brunno.shared.i18n.MessageKeys
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.annotation.Priority
import jakarta.enterprise.inject.Instance
import jakarta.ws.rs.Priorities
import jakarta.ws.rs.container.ContainerRequestContext
import jakarta.ws.rs.container.ContainerRequestFilter
import jakarta.ws.rs.container.ContainerResponseContext
import jakarta.ws.rs.container.ContainerResponseFilter
import jakarta.ws.rs.container.ResourceInfo
import jakarta.ws.rs.core.Context
import jakarta.ws.rs.core.HttpHeaders
import jakarta.ws.rs.core.Response
import jakarta.ws.rs.ext.Provider
import org.jboss.logging.Logger
import java.util.UUID

/**
 * Centralized JAX-RS filter enforcing `@RequiresFeature("<featureId>")` on
 * any current or future feature resource. Runs after authentication and AQK-26
 * active-session verification and is always registered (even without the
 * MongoDB catalog), so it never fails open:
 *
 * - invalid annotation value or missing evaluator: HTTP 500 (fail closed);
 * - anonymous caller: HTTP 401 with `WWW-Authenticate: Bearer`;
 * - disabled feature: HTTP 403 `FEATURE_DISABLED`;
 * - forbidden feature: HTTP 403 `FEATURE_ACCESS_DENIED`.
 *
 * Every response of a guarded resource (success or error) carries
 * `Cache-Control: private, no-store` and `Pragma: no-cache`.
 */
@Provider
@RequiresFeature("")
@Priority(Priorities.AUTHORIZATION + FILTER_PRIORITY_OFFSET)
class RequiresFeatureFilter(
    private val evaluator: Instance<FeatureAccessEvaluator>,
    private val identity: SecurityIdentity,
) : ContainerRequestFilter,
    ContainerResponseFilter {
    @Context
    lateinit var resourceInfo: ResourceInfo

    override fun filter(requestContext: ContainerRequestContext) {
        val annotations =
            listOfNotNull(
                resourceInfo.resourceClass?.getAnnotation(RequiresFeature::class.java),
                resourceInfo.resourceMethod?.getAnnotation(RequiresFeature::class.java),
            ).distinctBy { it.value.trim() }
        for (annotation in annotations) {
            val rejection = evaluateAnnotation(annotation)
            if (rejection != null) {
                requestContext.abortWith(withPrivateHeaders(rejection))
                return
            }
        }
    }

    override fun filter(
        requestContext: ContainerRequestContext,
        responseContext: ContainerResponseContext,
    ) {
        responseContext.headers.putSingle(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
        responseContext.headers.putSingle(PRAGMA, NO_CACHE)
    }

    private fun evaluateAnnotation(annotation: RequiresFeature): Response? {
        val featureId = annotation.value.trim()
        if (!FEATURE_SLUG.matches(featureId) || !evaluator.isResolvable) {
            log.errorf(
                "Feature gate misconfigured (validFeatureId=%s, evaluatorAvailable=%s)",
                FEATURE_SLUG.matches(featureId),
                evaluator.isResolvable,
            )
            return internalError()
        }
        val userId =
            if (identity.isAnonymous) {
                null
            } else {
                (identity.principal as? JWTCallerPrincipal)
                    ?.subject
                    ?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            }
        return if (userId == null) {
            Response
                .status(Response.Status.UNAUTHORIZED)
                .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                .build()
        } else {
            evaluateForUser(featureId, userId)
        }
    }

    private fun evaluateForUser(
        featureId: String,
        userId: UUID,
    ): Response? {
        val decision =
            runCatching { evaluator.get().evaluate(featureId, userId, identity.roles) }
                .getOrElse { failure ->
                    log.errorf(
                        "Feature access evaluation failed (featureId=%s, exception=%s)",
                        featureId,
                        failure.javaClass.simpleName,
                    )
                    return internalError()
                }
        return when (decision) {
            FeatureAccessDecision.ALLOWED -> null
            FeatureAccessDecision.DISABLED -> ModuleApiErrors.featureDisabledResponse()
            FeatureAccessDecision.ACCESS_DENIED -> ModuleApiErrors.featureAccessDeniedResponse()
        }
    }

    private fun internalError(): Response {
        val status = Response.Status.INTERNAL_SERVER_ERROR
        return ModuleApiErrors.errorResponse(status, MessageKeys.ERROR_MODULE_PROCESSING_FAILED)
    }

    private fun withPrivateHeaders(response: Response): Response =
        Response
            .fromResponse(response)
            .header(HttpHeaders.CACHE_CONTROL, PRIVATE_NO_STORE)
            .header(PRAGMA, NO_CACHE)
            .build()

    private companion object {
        val log: Logger = Logger.getLogger(RequiresFeatureFilter::class.java)
        val FEATURE_SLUG = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")
        const val PRIVATE_NO_STORE = "private, no-store"
        const val PRAGMA = "Pragma"
        const val NO_CACHE = "no-cache"
    }
}

private const val FILTER_PRIORITY_OFFSET = 10
