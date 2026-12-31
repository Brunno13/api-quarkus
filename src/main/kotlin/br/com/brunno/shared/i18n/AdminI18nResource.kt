package br.com.brunno.shared.i18n

import br.com.brunno.shared.admin.AdminUserNameResolver
import br.com.brunno.shared.admin.InvalidPaginationException
import br.com.brunno.shared.admin.PageResponse
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.error.HttpStatusErrorSupport
import br.com.brunno.shared.features.FeatureUserDirectory
import com.fasterxml.jackson.core.JsonProcessingException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.UnauthorizedException
import io.quarkus.security.identity.SecurityIdentity
import io.smallrye.jwt.auth.principal.JWTCallerPrincipal
import jakarta.annotation.security.RolesAllowed
import jakarta.enterprise.inject.Instance
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.DefaultValue
import jakarta.ws.rs.GET
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.QueryParam
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.util.UUID

data class UpsertI18nMessageRequest(
    val translations: Map<String, String?>? = null,
)

data class I18nMessageResponse(
    val key: String,
    val translations: Map<String, String>,
    val system: Boolean,
    val updatedAt: String,
    val updatedBy: String,
    val updatedByName: String? = null,
    val usageCount: Int = 0,
    val usedBy: List<I18nUsageReference>? = null,
) {
    companion object {
        fun from(
            entry: I18nEntry,
            updatedByName: String? = null,
            usageCount: Int = 0,
            usedBy: List<I18nUsageReference>? = null,
        ): I18nMessageResponse =
            I18nMessageResponse(
                key = entry.key,
                translations = entry.translations,
                system = entry.system,
                updatedAt = entry.updatedAt.toString(),
                updatedBy = entry.updatedBy,
                updatedByName = updatedByName,
                usageCount = usageCount,
                usedBy = usedBy,
            )
    }
}

/**
 * ADMIN CRUD over the single centralized `i18n_messages` dictionary (AQK-30 / AQK-32).
 * Updates invalidate the in-memory translation cache immediately; system keys
 * and keys referenced by menu groups or features cannot be deleted (`409`).
 */
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
@Path("/admin/i18n")
@RolesAllowed("ADMIN")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "I18n Dictionary Admin", description = "ADMIN endpoints for the centralized translation dictionary")
@APIResponse(
    responseCode = "400",
    description = "Invalid translation key, filter or pagination request",
    content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
)
@APIResponse(
    responseCode = "401",
    description = "Missing or revoked admin session",
    content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
)
@APIResponse(responseCode = "403", description = "ADMIN role required")
@APIResponse(
    responseCode = "500",
    description = "Translation operation failed",
    content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
)
class AdminI18nResource(
    private val i18nService: I18nService,
    private val userDirectory: Instance<FeatureUserDirectory>,
    private val identity: SecurityIdentity,
) {
    @GET
    @Operation(summary = "List translation entries in the centralized dictionary (paginated)")
    fun listEntries(
        @QueryParam("page") @DefaultValue("0") page: Int,
        @QueryParam("size") @DefaultValue("50") size: Int,
        @QueryParam("prefix") prefix: String?,
        @QueryParam("system") rawSystem: String?,
        @QueryParam("q") search: String?,
    ): PageResponse<I18nMessageResponse> {
        PageResponse.validate(page, size)
        val systemFilter = parseSystemFilter(rawSystem)
        val cleanPrefix = sanitizeI18nFilter(prefix, "prefix")
        val cleanQuery = sanitizeI18nFilter(search, "q")
        val filtered =
            i18nService.listEntries().filter { entry ->
                (cleanPrefix == null || entry.key.startsWith(cleanPrefix)) &&
                    (systemFilter == null || entry.system == systemFilter) &&
                    (cleanQuery == null || matchesQuery(entry, cleanQuery))
            }
        val paged = PageResponse.paginateInMemory(filtered, page, size)
        val usagesByKey = if (paged.items.isEmpty()) emptyMap() else i18nService.findAllUsages()
        val namesById = AdminUserNameResolver.resolveNames(userDirectory, paged.items.map { it.updatedBy })
        return PageResponse.of(
            items =
                paged.items.map { entry ->
                    I18nMessageResponse.from(
                        entry = entry,
                        updatedByName = AdminUserNameResolver.lookupName(namesById, entry.updatedBy),
                        usageCount = usagesByKey[entry.key]?.size ?: 0,
                    )
                },
            page = paged.page,
            size = paged.size,
            totalItems = paged.totalItems,
        )
    }

    @GET
    @Path("/{key}")
    @Operation(summary = "Get a translation entry by key with usage references")
    @APIResponse(
        responseCode = "404",
        description = "Translation key not found",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun getEntry(
        @PathParam("key") key: String,
    ): I18nMessageResponse = buildDetailResponse(i18nService.getEntry(key))

    @PUT
    @Path("/{key}")
    @Operation(summary = "Create or update a translation entry")
    fun upsertEntry(
        @PathParam("key") key: String,
        request: UpsertI18nMessageRequest?,
    ): I18nMessageResponse {
        val actorId = requireAdminId()
        val body = request ?: throw InvalidI18nDataException("Request body is required")
        val translations = body.translations ?: throw InvalidI18nDataException("Translations map is required")
        val saved = i18nService.upsertEntry(key, translations, actorId)
        log.infof(
            "Admin upserted i18n key (actorId=%s, key=%s, locales=%d)",
            actorId,
            saved.key,
            saved.translations.size,
        )
        return buildDetailResponse(saved)
    }

    @DELETE
    @Path("/{key}")
    @Operation(summary = "Delete a custom unused translation entry")
    @APIResponse(responseCode = "204", description = "Translation key deleted")
    @APIResponse(
        responseCode = "404",
        description = "Translation key not found",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "409",
        description = "Translation key is protected or currently in use",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun deleteEntry(
        @PathParam("key") key: String,
    ): Response {
        val actorId = requireAdminId()
        i18nService.deleteEntry(key)
        log.infof("Admin deleted i18n key (actorId=%s, key=%s)", actorId, key.trim())
        return Response.noContent().build()
    }

    @ServerExceptionMapper
    fun i18nError(failure: Exception): Response =
        when (failure) {
            is InvalidPaginationException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_ADMIN_INVALID_PAGINATION)
            }

            is InvalidI18nDataException, is JsonProcessingException -> {
                errorResponse(Response.Status.BAD_REQUEST, MessageKeys.ERROR_I18N_INVALID_REQUEST)
            }

            is I18nKeyNotFoundException -> {
                errorResponse(Response.Status.NOT_FOUND, MessageKeys.ERROR_I18N_KEY_NOT_FOUND)
            }

            is I18nKeyInUseException -> {
                errorResponse(Response.Status.CONFLICT, MessageKeys.ERROR_I18N_KEY_IN_USE)
            }

            else -> {
                HttpStatusErrorSupport.mapFrameworkError(
                    failure = failure,
                    badRequestKey = MessageKeys.ERROR_I18N_INVALID_REQUEST,
                    notFoundKey = MessageKeys.ERROR_I18N_KEY_NOT_FOUND,
                    fallback = { internalError(failure) },
                )
            }
        }

    private fun buildDetailResponse(entry: I18nEntry): I18nMessageResponse {
        val usages = i18nService.findUsages(entry.key)
        val names = AdminUserNameResolver.resolveNames(userDirectory, listOf(entry.updatedBy))
        return I18nMessageResponse.from(
            entry = entry,
            updatedByName = AdminUserNameResolver.lookupName(names, entry.updatedBy),
            usageCount = usages.size,
            usedBy = usages,
        )
    }

    private fun parseSystemFilter(rawSystem: String?): Boolean? =
        when (rawSystem?.trim()?.lowercase()) {
            null, "" -> null
            "true" -> true
            "false" -> false
            else -> throw InvalidI18nDataException("Invalid system filter")
        }

    private fun matchesQuery(
        entry: I18nEntry,
        query: String,
    ): Boolean =
        entry.key.lowercase().contains(query) ||
            entry.translations.values.any { value -> value.lowercase().contains(query) }

    private fun internalError(failure: Exception): Response {
        log.errorf("I18n processing failed (exception=%s)", failure.javaClass.simpleName)
        return errorResponse(Response.Status.INTERNAL_SERVER_ERROR, MessageKeys.ERROR_I18N_PROCESSING_FAILED)
    }

    private fun errorResponse(
        status: Response.Status,
        detailKey: String,
    ): Response =
        Response
            .status(status)
            .type(MediaType.APPLICATION_JSON_TYPE)
            .entity(ApiErrorResponse.localized(status.reasonPhrase, status.statusCode, detailKey))
            .build()

    private fun requireAdminId(): UUID {
        val subject = (identity.principal as? JWTCallerPrincipal)?.subject ?: throw UnauthorizedException()
        return runCatching { UUID.fromString(subject) }.getOrElse { throw UnauthorizedException() }
    }

    private companion object {
        val log: Logger = Logger.getLogger(AdminI18nResource::class.java)
    }
}

private const val MAX_I18N_FILTER_LENGTH = 100

private fun sanitizeI18nFilter(
    raw: String?,
    field: String,
): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (trimmed.length > MAX_I18N_FILTER_LENGTH || trimmed.any(Char::isISOControl)) {
        throw InvalidI18nDataException("Invalid $field filter")
    }
    return trimmed.lowercase()
}
