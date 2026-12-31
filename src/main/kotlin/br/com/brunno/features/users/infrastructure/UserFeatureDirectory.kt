package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.shared.features.FeatureUserDirectory
import br.com.brunno.shared.features.FeatureUserSummary
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/** Exposes user existence and minimal display metadata through the shared contract. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class UserFeatureDirectory(
    private val users: UserRepository,
    private val adminUsers: UserAdminRepository,
) : FeatureUserDirectory {
    override fun exists(userId: UUID): Boolean = users.findById(userId) != null

    override fun findSummariesByIds(userIds: Set<UUID>): Map<UUID, FeatureUserSummary> =
        adminUsers
            .findByIds(userIds)
            .mapValues { (_, user) ->
                FeatureUserSummary(
                    id = user.id,
                    name = user.name,
                    email = user.email,
                    enabled = user.enabled,
                )
            }
}
