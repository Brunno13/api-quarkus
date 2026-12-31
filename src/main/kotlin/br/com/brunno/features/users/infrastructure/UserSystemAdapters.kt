package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.application.UserLoginTracker
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.shared.admin.SystemUserStats
import br.com.brunno.shared.admin.SystemUserStatsProvider
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import java.time.Instant
import java.util.UUID

/** Bridges `features.auth` last-login tracking to MongoDB without breaking `ARCH005`. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class DefaultUserLoginTracker(
    private val adminUsers: UserAdminRepository,
) : UserLoginTracker {
    override fun recordLastLogin(
        userId: UUID,
        at: Instant,
    ) {
        adminUsers.recordLastLogin(userId, at)
    }
}

/** Exposes aggregate account counts to `GET /admin/system/overview` without coupling `shared` to `users`. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class DefaultSystemUserStatsProvider(
    private val adminUsers: UserAdminRepository,
) : SystemUserStatsProvider {
    override fun read(): SystemUserStats =
        SystemUserStats(
            totalUsers = adminUsers.countAll(),
            activeUsers = adminUsers.countActive(),
            activeAdminCount = adminUsers.countActiveAdmins(),
        )
}
