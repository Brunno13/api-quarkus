package br.com.brunno.features.modules.api

import br.com.brunno.features.modules.application.AppHomeView
import br.com.brunno.features.modules.application.AppMenuView
import br.com.brunno.features.modules.application.HomeWidgetView
import br.com.brunno.features.modules.application.MenuGroupView
import br.com.brunno.features.modules.application.MenuItemView
import br.com.brunno.features.modules.domain.FeatureAccessMode
import br.com.brunno.features.modules.domain.FeatureDefinition
import br.com.brunno.features.modules.domain.FeatureGroup
import br.com.brunno.features.modules.domain.FeatureValidation
import br.com.brunno.features.modules.domain.InvalidModuleDataException
import br.com.brunno.features.modules.domain.StoredFeatureSummary
import br.com.brunno.features.modules.domain.UserFeaturePermission
import jakarta.validation.constraints.NotBlank
import java.util.UUID

data class MenuItemResponse(
    val featureId: String,
    val title: String,
    val description: String,
    val icon: String,
    val order: Int,
    val minAppVersion: String,
    val badgeCount: Int?,
    val badgeTone: String?,
) {
    companion object {
        fun from(
            view: MenuItemView,
            translate: (String) -> String,
        ): MenuItemResponse =
            MenuItemResponse(
                featureId = view.featureId,
                title = translate(view.titleKey),
                description = translate(view.descriptionKey),
                icon = view.icon,
                order = view.order,
                minAppVersion = view.minAppVersion,
                badgeCount = view.badgeCount,
                badgeTone = view.badgeTone,
            )
    }
}

data class MenuGroupResponse(
    val id: String,
    val title: String,
    val description: String?,
    val order: Int,
    val items: List<MenuItemResponse>,
) {
    companion object {
        fun from(
            view: MenuGroupView,
            translate: (String) -> String,
        ): MenuGroupResponse =
            MenuGroupResponse(
                id = view.id,
                title = translate(view.titleKey),
                description = view.descriptionKey?.let(translate),
                order = view.order,
                items = view.items.map { item -> MenuItemResponse.from(item, translate) },
            )
    }
}

data class AppMenuResponse(
    val generatedAt: String,
    val groups: List<MenuGroupResponse>,
) {
    companion object {
        fun from(
            view: AppMenuView,
            translate: (String) -> String,
        ): AppMenuResponse =
            AppMenuResponse(
                generatedAt = view.generatedAt.toString(),
                groups = view.groups.map { group -> MenuGroupResponse.from(group, translate) },
            )
    }
}

data class HomeWidgetResponse(
    val featureId: String,
    val title: String,
    val icon: String,
    val actionLabel: String?,
    val order: Int,
    val minAppVersion: String,
    val status: String,
    val schemaVersion: Int?,
    val badgeCount: Int?,
    val badgeTone: String?,
    val updatedAt: String?,
    val summary: Map<String, Any?>?,
) {
    companion object {
        fun from(
            view: HomeWidgetView,
            translate: (String) -> String,
        ): HomeWidgetResponse =
            HomeWidgetResponse(
                featureId = view.featureId,
                title = translate(view.titleKey),
                icon = view.icon,
                actionLabel = view.actionLabelKey?.let(translate),
                order = view.order,
                minAppVersion = view.minAppVersion,
                status = view.status.name,
                schemaVersion = view.schemaVersion,
                badgeCount = view.badgeCount,
                badgeTone = view.badgeTone,
                updatedAt = view.updatedAt?.toString(),
                summary = view.summary,
            )
    }
}

data class AppHomeResponse(
    val generatedAt: String,
    val widgets: List<HomeWidgetResponse>,
) {
    companion object {
        fun from(
            view: AppHomeView,
            translate: (String) -> String,
        ): AppHomeResponse =
            AppHomeResponse(
                generatedAt = view.generatedAt.toString(),
                widgets = view.widgets.map { widget -> HomeWidgetResponse.from(widget, translate) },
            )
    }
}

data class UpsertFeatureGroupRequest(
    @field:NotBlank
    val titleKey: String = "",
    val descriptionKey: String? = null,
    val order: Int = 0,
    val enabled: Boolean = true,
) {
    fun toDomain(groupId: String): FeatureGroup =
        FeatureGroup(
            id = FeatureValidation.requireSlug(groupId, "groupId"),
            titleKey = FeatureValidation.requireI18nKey(titleKey, "titleKey"),
            descriptionKey = FeatureValidation.optionalI18nKey(descriptionKey, "descriptionKey"),
            order = FeatureValidation.requireOrder(order, "order"),
            enabled = enabled,
        )
}

data class FeatureGroupResponse(
    val id: String,
    val titleKey: String,
    val descriptionKey: String?,
    val order: Int,
    val enabled: Boolean,
) {
    companion object {
        fun from(group: FeatureGroup): FeatureGroupResponse =
            FeatureGroupResponse(
                id = group.id,
                titleKey = group.titleKey,
                descriptionKey = group.descriptionKey,
                order = group.order,
                enabled = group.enabled,
            )
    }
}

data class UpsertFeatureRequest(
    @field:NotBlank
    val groupId: String = "",
    @field:NotBlank
    val titleKey: String = "",
    @field:NotBlank
    val descriptionKey: String = "",
    @field:NotBlank
    val icon: String = "",
    val order: Int = 0,
    val enabled: Boolean = true,
    @field:NotBlank
    val minAppVersion: String = "1.0.0",
    val showOnHome: Boolean = false,
    val homeOrder: Int? = null,
    val homeActionLabelKey: String? = null,
    val accessMode: String = FeatureAccessMode.ALL_AUTHENTICATED.name,
    val allowedRoles: Set<String> = emptySet(),
    val config: Map<String, Any?> = emptyMap(),
) {
    fun toDomain(featureId: String): FeatureDefinition {
        val mode =
            runCatching { FeatureAccessMode.valueOf(accessMode.trim().uppercase()) }
                .getOrElse { throw InvalidModuleDataException("Invalid accessMode") }
        return FeatureDefinition(
            id = FeatureValidation.requireSlug(featureId, "featureId"),
            groupId = FeatureValidation.requireSlug(groupId, "groupId"),
            titleKey = FeatureValidation.requireI18nKey(titleKey, "titleKey"),
            descriptionKey = FeatureValidation.requireI18nKey(descriptionKey, "descriptionKey"),
            icon = FeatureValidation.requireSlug(icon, "icon"),
            order = FeatureValidation.requireOrder(order, "order"),
            enabled = enabled,
            minAppVersion = FeatureValidation.requireSemVer(minAppVersion),
            showOnHome = showOnHome,
            homeOrder = homeOrder?.let { FeatureValidation.requireOrder(it, "homeOrder") },
            homeActionLabelKey = FeatureValidation.optionalI18nKey(homeActionLabelKey, "homeActionLabelKey"),
            accessMode = mode,
            allowedRoles = FeatureValidation.requireRoles(allowedRoles),
            config = FeatureValidation.validatePayloadMap(config, "config"),
        )
    }
}

data class FeatureDefinitionResponse(
    val id: String,
    val groupId: String,
    val titleKey: String,
    val descriptionKey: String,
    val icon: String,
    val order: Int,
    val enabled: Boolean,
    val minAppVersion: String,
    val showOnHome: Boolean,
    val homeOrder: Int?,
    val homeActionLabelKey: String?,
    val accessMode: String,
    val allowedRoles: List<String>,
    val config: Map<String, Any?>,
) {
    companion object {
        fun from(def: FeatureDefinition): FeatureDefinitionResponse =
            FeatureDefinitionResponse(
                id = def.id,
                groupId = def.groupId,
                titleKey = def.titleKey,
                descriptionKey = def.descriptionKey,
                icon = def.icon,
                order = def.order,
                enabled = def.enabled,
                minAppVersion = def.minAppVersion,
                showOnHome = def.showOnHome,
                homeOrder = def.homeOrder,
                homeActionLabelKey = def.homeActionLabelKey,
                accessMode = def.accessMode.name,
                allowedRoles = def.allowedRoles.sorted(),
                config = def.config,
            )
    }
}

data class UserFeaturePermissionsResponse(
    val userId: String,
    val featureIds: List<String>,
)

data class UserFeaturePermissionResponse(
    val userId: String,
    val featureId: String,
    val grantedAt: String,
    val grantedBy: String,
) {
    companion object {
        fun from(permission: UserFeaturePermission): UserFeaturePermissionResponse =
            UserFeaturePermissionResponse(
                userId = permission.userId.toString(),
                featureId = permission.featureId,
                grantedAt = permission.grantedAt.toString(),
                grantedBy = permission.grantedBy.toString(),
            )
    }
}

data class UpsertFeatureSummaryRequest(
    val schemaVersion: Int = 1,
    val badgeCount: Int? = null,
    val badgeTone: String? = null,
    val summary: Map<String, Any?> = emptyMap(),
)

data class FeatureSummaryAdminResponse(
    val userId: String,
    val featureId: String,
    val schemaVersion: Int,
    val badgeCount: Int?,
    val badgeTone: String?,
    val updatedAt: String,
    val summary: Map<String, Any?>,
) {
    companion object {
        fun from(stored: StoredFeatureSummary): FeatureSummaryAdminResponse =
            FeatureSummaryAdminResponse(
                userId = stored.userId.toString(),
                featureId = stored.featureId,
                schemaVersion = stored.schemaVersion,
                badgeCount = stored.badgeCount,
                badgeTone = stored.badgeTone,
                updatedAt = stored.updatedAt.toString(),
                summary = stored.summary,
            )
    }
}
