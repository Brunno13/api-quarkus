package br.com.brunno.shared.admin

import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.HttpStatusErrorSupport
import br.com.brunno.shared.features.FeatureUserDirectory
import br.com.brunno.shared.i18n.I18nService
import br.com.brunno.shared.i18n.MessageKeys
import br.com.brunno.shared.i18n.countEntries
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.annotation.security.RolesAllowed
import jakarta.enterprise.inject.Instance
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.config.inject.ConfigProperty
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.util.UUID

/** Thrown when administrative pagination query parameters are out of bounds (`400`). */
class InvalidPaginationException : RuntimeException("Invalid pagination parameters")

/** Standard paginated response envelope used across all AQK-32 ADMIN listings. */
data class PageResponse<T>(
    val items: List<T>,
    val page: Int,
    val size: Int,
    val totalItems: Long,
    val totalPages: Int,
) {
    companion object {
        const val DEFAULT_PAGE = 0
        const val DEFAULT_SIZE = 20
        const val DEFAULT_I18N_SIZE = 50
        const val MAX_SIZE = 100

        fun validate(
            page: Int,
            size: Int,
        ) {
            if (page < 0 || size !in 1..MAX_SIZE) {
                throw InvalidPaginationException()
            }
        }

        fun totalPages(
            totalItems: Long,
            size: Int,
        ): Int = if (totalItems <= 0L) 0 else ((totalItems + size - 1) / size).toInt()

        fun <T> of(
            items: List<T>,
            page: Int,
            size: Int,
            totalItems: Long,
        ): PageResponse<T> =
            PageResponse(
                items = items,
                page = page,
                size = size,
                totalItems = totalItems,
                totalPages = totalPages(totalItems, size),
            )

        fun <T> paginateInMemory(
            allItems: List<T>,
            page: Int,
            size: Int,
        ): PageResponse<T> {
            validate(page, size)
            val from = page.toLong() * size.toLong()
            val sliced =
                if (from >= allItems.size.toLong()) {
                    emptyList()
                } else {
                    val start = from.toInt()
                    val end = minOf(allItems.size, start + size)
                    allItems.subList(start, end)
                }
            return of(sliced, page, size, allItems.size.toLong())
        }
    }
}

/** Resolves human-readable display names for audit actor UUIDs without coupling `shared` to `users`. */
internal object AdminUserNameResolver {
    fun resolveNames(
        directory: Instance<FeatureUserDirectory>,
        rawIds: Collection<String>,
    ): Map<UUID, String> {
        val uuids = rawIds.mapNotNull { raw -> runCatching { UUID.fromString(raw) }.getOrNull() }.toSet()
        return if (!directory.isResolvable || uuids.isEmpty()) {
            emptyMap()
        } else {
            directory.get().findNamesByIds(uuids)
        }
    }

    fun lookupName(
        namesById: Map<UUID, String>,
        rawActorId: String,
    ): String? = runCatching { UUID.fromString(rawActorId) }.getOrNull()?.let(namesById::get)
}

data class SystemUserStats(
    val totalUsers: Long,
    val activeUsers: Long,
    val activeAdminCount: Long,
)

fun interface SystemUserStatsProvider {
    fun read(): SystemUserStats
}

data class WebSessionPolicySummary(
    val accessTokenTtlSeconds: Long,
    val idleTimeoutSeconds: Long,
    val absoluteTimeoutSeconds: Long,
    val maxActiveSessions: Int,
)

data class SystemSessionCounts(
    val total: Long,
    val mobile: Long,
    val web: Long,
)

data class SystemAuthOverview(
    val webAuthEnabled: Boolean,
    val webSessionPolicy: WebSessionPolicySummary,
    val activeSessions: SystemSessionCounts,
)

fun interface SystemAuthOverviewProvider {
    fun read(): SystemAuthOverview
}

data class SystemFeatureCounts(
    val total: Long,
    val active: Long,
    val inactive: Long,
)

data class SystemCatalogStats(
    val featureGroups: Long,
    val features: SystemFeatureCounts,
)

fun interface SystemCatalogStatsProvider {
    fun read(): SystemCatalogStats
}

data class SystemOverviewResponse(
    val defaultLocale: String,
    val supportedLocales: List<String>,
    val s3AvatarEnabled: Boolean,
    val webAuthEnabled: Boolean,
    val webSessionPolicy: WebSessionPolicySummary,
    val totalUsers: Long,
    val activeUsers: Long,
    val activeAdminCount: Long,
    val featureGroups: Long,
    val features: SystemFeatureCounts,
    val i18nKeys: Long,
    val activeSessions: SystemSessionCounts,
)

/**
 * Read-only operational overview for the Web Admin Panel (AQK-32).
 * Never exposes secrets, URIs, credentials or fixed client icon catalogs.
 */
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
@Path("/admin/system")
@RolesAllowed("ADMIN")
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "System Admin", description = "Read-only operational overview for administrators")
@APIResponse(responseCode = "200", description = "Safe operational overview metrics")
@APIResponse(responseCode = "401", description = "Missing or revoked admin session")
@APIResponse(responseCode = "403", description = "ADMIN role required")
@APIResponse(responseCode = "500", description = "Overview could not be collected")
class AdminSystemOverviewResource(
    private val i18nService: I18nService,
    private val userStatsProvider: Instance<SystemUserStatsProvider>,
    private val authOverviewProvider: Instance<SystemAuthOverviewProvider>,
    private val catalogStatsProvider: Instance<SystemCatalogStatsProvider>,
    @ConfigProperty(name = "app.storage.s3.enabled", defaultValue = "false")
    private val s3AvatarEnabled: Boolean,
) {
    @GET
    @Path("/overview")
    @Operation(
        summary = "Get safe system overview metrics",
        description =
            "Returns non-sensitive capacity flags, Web session policy defaults, account/admin counts, " +
                "catalog totals, i18n key count, and active session counts by channel. Requires ADMIN.",
    )
    fun overview(): Response {
        val users = if (userStatsProvider.isResolvable) userStatsProvider.get().read() else null
        val auth = if (authOverviewProvider.isResolvable) authOverviewProvider.get().read() else null
        val catalog = if (catalogStatsProvider.isResolvable) catalogStatsProvider.get().read() else null
        return if (users == null || auth == null || catalog == null) {
            unavailable()
        } else {
            Response
                .ok(
                    SystemOverviewResponse(
                        defaultLocale = i18nService.settings.defaultLocale,
                        supportedLocales = i18nService.settings.supportedLocales,
                        s3AvatarEnabled = s3AvatarEnabled,
                        webAuthEnabled = auth.webAuthEnabled,
                        webSessionPolicy = auth.webSessionPolicy,
                        totalUsers = users.totalUsers,
                        activeUsers = users.activeUsers,
                        activeAdminCount = users.activeAdminCount,
                        featureGroups = catalog.featureGroups,
                        features = catalog.features,
                        i18nKeys = i18nService.countEntries(),
                        activeSessions = auth.activeSessions,
                    ),
                ).build()
        }
    }

    @ServerExceptionMapper
    fun overviewError(failure: Exception): Response =
        HttpStatusErrorSupport.mapFrameworkError(
            failure = failure,
            badRequestKey = MessageKeys.ERROR_COMMON_BAD_REQUEST,
            notFoundKey = MessageKeys.ERROR_COMMON_NOT_FOUND,
            fallback = {
                log.errorf("System overview collection failed (exception=%s)", failure.javaClass.simpleName)
                unavailable()
            },
        )

    private fun unavailable(): Response =
        Response
            .status(Response.Status.INTERNAL_SERVER_ERROR)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(
                ApiErrorResponse.localized(
                    Response.Status.INTERNAL_SERVER_ERROR.reasonPhrase,
                    Response.Status.INTERNAL_SERVER_ERROR.statusCode,
                    MessageKeys.ERROR_COMMON_INTERNAL,
                ),
            ).build()

    private companion object {
        val log: Logger = Logger.getLogger(AdminSystemOverviewResource::class.java)
    }
}
