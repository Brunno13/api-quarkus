package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.application.GetAppHomeUseCase
import br.com.brunno.features.modules.application.GetAppMenuUseCase
import br.com.brunno.shared.error.ApiErrorResponse
import br.com.brunno.shared.i18n.I18nService
import br.com.brunno.shared.i18n.RequestLocaleContext
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.Authenticated
import io.quarkus.security.identity.SecurityIdentity
import jakarta.ws.rs.GET
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.media.Content
import org.eclipse.microprofile.openapi.annotations.media.Schema
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.resteasy.reactive.server.ServerExceptionMapper

@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
@Path("/app")
@Authenticated
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "App Modules", description = "Dynamic menu and standardized Home summary endpoints")
@APIResponses(
    value = [
        APIResponse(
            responseCode = "401",
            description = "Missing, invalid or revoked session token",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
        APIResponse(
            responseCode = "500",
            description = "Module processing failed",
            content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
        ),
    ],
)
class AppModulesResource(
    private val getAppMenuUseCase: GetAppMenuUseCase,
    private val getAppHomeUseCase: GetAppHomeUseCase,
    private val i18nService: I18nService,
    private val localeContext: RequestLocaleContext,
    private val identity: SecurityIdentity,
) {
    private fun translator(): (String) -> String {
        val locale = localeContext.locale
        return { key -> i18nService.translate(key, locale) }
    }

    @GET
    @Path("/menu")
    @Operation(
        summary = "Get dynamic feature menu",
        description =
            "Returns enabled groups and permitted features ordered by the server. " +
                "Disabled or unauthorized items and empty groups are omitted; permitted items " +
                "always include minAppVersion so older clients can prompt an update.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Ordered menu groups and items",
        content = [Content(schema = Schema(implementation = AppMenuResponse::class))],
    )
    fun menu(): AppMenuResponse =
        AppMenuResponse.from(
            getAppMenuUseCase.execute(ModuleApiErrors.requireUserId(identity), identity.roles),
            translator(),
        )

    @GET
    @Path("/home")
    @Operation(
        summary = "Get standardized Home summary widgets",
        description =
            "Returns an ordered list of standardized summary envelopes for enabled features " +
                "configured with showOnHome=true and permitted to the caller. Individual widget " +
                "failures degrade to status=UNAVAILABLE without failing the entire response.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Ordered Home widgets (empty array when none are active)",
        content = [Content(schema = Schema(implementation = AppHomeResponse::class))],
    )
    fun home(): AppHomeResponse =
        AppHomeResponse.from(
            getAppHomeUseCase.executeAll(
                ModuleApiErrors.requireUserId(identity),
                identity.roles,
                localeContext.locale,
            ),
            translator(),
        )

    @GET
    @Path("/home/{featureId}")
    @Operation(
        summary = "Get one Home summary widget",
        description =
            "Refreshes a single standardized Home widget (used by isolated per-widget retry). " +
                "Returns 403 FEATURE_DISABLED or FEATURE_ACCESS_DENIED when unavailable to the caller.",
    )
    @APIResponse(
        responseCode = "200",
        description = "Single standardized Home widget envelope",
        content = [Content(schema = Schema(implementation = HomeWidgetResponse::class))],
    )
    @APIResponse(
        responseCode = "400",
        description = "Invalid feature identifier",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "403",
        description = "Feature disabled (FEATURE_DISABLED) or access denied (FEATURE_ACCESS_DENIED)",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    @APIResponse(
        responseCode = "404",
        description = "Feature is not configured to appear on Home",
        content = [Content(schema = Schema(implementation = ApiErrorResponse::class))],
    )
    fun homeWidget(
        @PathParam("featureId") featureId: String,
    ): HomeWidgetResponse =
        HomeWidgetResponse.from(
            getAppHomeUseCase.executeSingle(
                featureId,
                ModuleApiErrors.requireUserId(identity),
                identity.roles,
                localeContext.locale,
            ),
            translator(),
        )

    @ServerExceptionMapper
    fun moduleError(failure: Exception): Response = ModuleApiErrors.mapError(failure)
}
