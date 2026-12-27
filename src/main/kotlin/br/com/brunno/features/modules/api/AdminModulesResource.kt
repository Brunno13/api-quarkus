package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.application.FallbackSummaryCommand
import br.com.brunno.features.modules.application.ManageFeatureAccessUseCase
import br.com.brunno.features.modules.application.ManageFeatureCatalogUseCase
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.security.identity.SecurityIdentity
import jakarta.annotation.security.RolesAllowed
import jakarta.validation.Valid
import jakarta.ws.rs.Consumes
import jakarta.ws.rs.DELETE
import jakarta.ws.rs.GET
import jakarta.ws.rs.PUT
import jakarta.ws.rs.Path
import jakarta.ws.rs.PathParam
import jakarta.ws.rs.Produces
import jakarta.ws.rs.core.MediaType
import jakarta.ws.rs.core.Response
import org.eclipse.microprofile.openapi.annotations.Operation
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse
import org.eclipse.microprofile.openapi.annotations.responses.APIResponses
import org.eclipse.microprofile.openapi.annotations.tags.Tag
import org.jboss.logging.Logger
import org.jboss.resteasy.reactive.server.ServerExceptionMapper
import java.util.UUID

@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
@Path("/admin")
@RolesAllowed("ADMIN")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(name = "Feature Modules Admin", description = "ADMIN endpoints for menu groups and feature definitions")
@APIResponses(
    value = [
        APIResponse(responseCode = "400", description = "Invalid admin module request"),
        APIResponse(responseCode = "401", description = "Missing or revoked admin session"),
        APIResponse(responseCode = "403", description = "ADMIN role required"),
        APIResponse(responseCode = "404", description = "Catalog item not found"),
        APIResponse(responseCode = "500", description = "Catalog operation failed"),
    ],
)
class AdminModulesResource(
    private val catalogUseCase: ManageFeatureCatalogUseCase,
    private val identity: SecurityIdentity,
) {
    @GET
    @Path("/feature-groups")
    @Operation(summary = "List feature menu groups")
    fun listGroups(): List<FeatureGroupResponse> = catalogUseCase.listGroups().map(FeatureGroupResponse::from)

    @PUT
    @Path("/feature-groups/{groupId}")
    @Operation(summary = "Create or update a feature menu group")
    fun upsertGroup(
        @PathParam("groupId") groupId: String,
        @Valid request: UpsertFeatureGroupRequest?,
    ): FeatureGroupResponse {
        val actorId = ModuleApiErrors.requireUserId(identity)
        val body = request ?: throw InvalidModuleDataException("Request body is required")
        val saved = catalogUseCase.saveGroup(body.toDomain(groupId))
        log.infof(
            "Admin upserted feature group (actorId=%s, groupId=%s, enabled=%s)",
            actorId,
            saved.id,
            saved.enabled,
        )
        return FeatureGroupResponse.from(saved)
    }

    @DELETE
    @Path("/feature-groups/{groupId}")
    @Operation(summary = "Delete an empty feature menu group")
    @APIResponse(responseCode = "204", description = "Group deleted")
    @APIResponse(responseCode = "409", description = "Group still contains features")
    fun deleteGroup(
        @PathParam("groupId") groupId: String,
    ): Response {
        val actorId = ModuleApiErrors.requireUserId(identity)
        catalogUseCase.deleteGroup(groupId)
        log.infof("Admin deleted feature group (actorId=%s, groupId=%s)", actorId, groupId.trim())
        return Response.noContent().build()
    }

    @GET
    @Path("/features")
    @Operation(summary = "List feature definitions")
    fun listFeatures(): List<FeatureDefinitionResponse> =
        catalogUseCase
            .listFeatures()
            .map(FeatureDefinitionResponse::from)

    @GET
    @Path("/features/{featureId}")
    @Operation(summary = "Get a feature definition")
    fun getFeature(
        @PathParam("featureId") featureId: String,
    ): FeatureDefinitionResponse = FeatureDefinitionResponse.from(catalogUseCase.getFeature(featureId))

    @PUT
    @Path("/features/{featureId}")
    @Operation(summary = "Create or update a feature definition")
    fun upsertFeature(
        @PathParam("featureId") featureId: String,
        @Valid request: UpsertFeatureRequest?,
    ): FeatureDefinitionResponse {
        val actorId = ModuleApiErrors.requireUserId(identity)
        val body = request ?: throw InvalidModuleDataException("Request body is required")
        val saved = catalogUseCase.saveFeature(body.toDomain(featureId))
        log.infof(
            "Admin upserted feature (actorId=%s, featureId=%s, enabled=%s, accessMode=%s)",
            actorId,
            saved.id,
            saved.enabled,
            saved.accessMode.name,
        )
        return FeatureDefinitionResponse.from(saved)
    }

    @DELETE
    @Path("/features/{featureId}")
    @Operation(summary = "Delete a feature definition, its permissions and fallback summaries")
    @APIResponse(responseCode = "204", description = "Feature deleted")
    fun deleteFeature(
        @PathParam("featureId") featureId: String,
    ): Response {
        val actorId = ModuleApiErrors.requireUserId(identity)
        catalogUseCase.deleteFeature(featureId)
        log.infof("Admin deleted feature (actorId=%s, featureId=%s)", actorId, featureId.trim())
        return Response.noContent().build()
    }

    @ServerExceptionMapper
    fun moduleError(failure: Exception): Response = ModuleApiErrors.mapError(failure)

    private companion object {
        val log: Logger = Logger.getLogger(AdminModulesResource::class.java)
    }
}

@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
@Path("/admin")
@RolesAllowed("ADMIN")
@Consumes(MediaType.APPLICATION_JSON)
@Produces(MediaType.APPLICATION_JSON)
@Tag(
    name = "Feature Modules Admin",
    description = "ADMIN endpoints for user feature permissions and fallback summaries",
)
@APIResponse(responseCode = "400", description = "Invalid access or summary request")
@APIResponse(responseCode = "401", description = "Missing or revoked admin session")
@APIResponse(responseCode = "403", description = "ADMIN role required")
@APIResponse(responseCode = "404", description = "Feature or user not found")
@APIResponse(responseCode = "500", description = "Access or summary operation failed")
class AdminFeatureAccessResource(
    private val accessUseCase: ManageFeatureAccessUseCase,
    private val identity: SecurityIdentity,
) {
    @GET
    @Path("/users/{userId}/features")
    @Operation(summary = "List feature IDs explicitly granted to a user")
    fun listUserPermissions(
        @PathParam("userId") userId: UUID,
    ): UserFeaturePermissionsResponse =
        UserFeaturePermissionsResponse(
            userId = userId.toString(),
            featureIds = accessUseCase.listPermissions(userId).toList(),
        )

    @PUT
    @Path("/users/{userId}/features/{featureId}")
    @Operation(summary = "Grant a user explicit access to a feature")
    fun grantPermission(
        @PathParam("userId") userId: UUID,
        @PathParam("featureId") featureId: String,
    ): UserFeaturePermissionResponse {
        val actorId = ModuleApiErrors.requireUserId(identity)
        val granted = accessUseCase.grant(userId, featureId, actorId)
        log.infof(
            "Admin granted feature permission (actorId=%s, userId=%s, featureId=%s)",
            actorId,
            userId,
            granted.featureId,
        )
        return UserFeaturePermissionResponse.from(granted)
    }

    @DELETE
    @Path("/users/{userId}/features/{featureId}")
    @Operation(summary = "Revoke a user's explicit access to a feature")
    @APIResponse(responseCode = "204", description = "Permission revoked")
    fun revokePermission(
        @PathParam("userId") userId: UUID,
        @PathParam("featureId") featureId: String,
    ): Response {
        val actorId = ModuleApiErrors.requireUserId(identity)
        accessUseCase.revoke(userId, featureId)
        log.infof(
            "Admin revoked feature permission (actorId=%s, userId=%s, featureId=%s)",
            actorId,
            userId,
            featureId.trim(),
        )
        return Response.noContent().build()
    }

    @PUT
    @Path("/features/{featureId}/summaries/{userId}")
    @Operation(summary = "Store a fallback Home summary for a user and feature")
    fun upsertSummary(
        @PathParam("featureId") featureId: String,
        @PathParam("userId") userId: UUID,
        request: UpsertFeatureSummaryRequest?,
    ): FeatureSummaryAdminResponse {
        val actorId = ModuleApiErrors.requireUserId(identity)
        val body = request ?: throw InvalidModuleDataException("Request body is required")
        val saved =
            accessUseCase.saveFallbackSummary(
                featureId = featureId,
                userId = userId,
                command =
                    FallbackSummaryCommand(
                        schemaVersion = body.schemaVersion,
                        badgeCount = body.badgeCount,
                        badgeTone = body.badgeTone,
                        summary = body.summary,
                    ),
            )
        log.infof(
            "Admin upserted fallback summary (actorId=%s, userId=%s, featureId=%s)",
            actorId,
            userId,
            saved.featureId,
        )
        return FeatureSummaryAdminResponse.from(saved)
    }

    @DELETE
    @Path("/features/{featureId}/summaries/{userId}")
    @Operation(summary = "Delete a fallback Home summary for a user and feature")
    @APIResponse(responseCode = "204", description = "Summary deleted")
    fun deleteSummary(
        @PathParam("featureId") featureId: String,
        @PathParam("userId") userId: UUID,
    ): Response {
        val actorId = ModuleApiErrors.requireUserId(identity)
        accessUseCase.deleteFallbackSummary(featureId, userId)
        log.infof(
            "Admin deleted fallback summary (actorId=%s, userId=%s, featureId=%s)",
            actorId,
            userId,
            featureId.trim(),
        )
        return Response.noContent().build()
    }

    @ServerExceptionMapper
    fun moduleError(failure: Exception): Response = ModuleApiErrors.mapError(failure)

    private companion object {
        val log: Logger = Logger.getLogger(AdminFeatureAccessResource::class.java)
    }
}
