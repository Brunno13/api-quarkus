package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.UserRepository
import br.com.brunno.shared.features.FeatureUserDirectory
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

/** Exposes user existence to feature ADMIN operations through the shared contract. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class UserFeatureDirectory(
    private val users: UserRepository,
) : FeatureUserDirectory {
    override fun exists(userId: UUID): Boolean = users.findById(userId) != null
}
