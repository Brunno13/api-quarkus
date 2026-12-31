package br.com.brunno.features.auth.infrastructure

import br.com.brunno.features.auth.application.InvalidInitialPasswordException
import br.com.brunno.features.auth.application.PasswordHasher
import br.com.brunno.features.auth.application.WebAuthPolicy
import br.com.brunno.features.auth.application.hashInitialPassword
import br.com.brunno.features.auth.application.isValidInitialPassword
import br.com.brunno.features.auth.domain.AuthSessionChannel
import br.com.brunno.features.auth.domain.AuthSessionRepository
import br.com.brunno.features.auth.domain.UserCredentialRepository
import br.com.brunno.features.users.application.UserCredentialAdminPort
import br.com.brunno.features.users.domain.UserInvalidPasswordException
import br.com.brunno.shared.admin.SystemAuthOverview
import br.com.brunno.shared.admin.SystemAuthOverviewProvider
import br.com.brunno.shared.admin.SystemSessionCounts
import br.com.brunno.shared.admin.WebSessionPolicySummary
import io.quarkus.arc.properties.IfBuildProperty
import jakarta.enterprise.context.ApplicationScoped
import jakarta.enterprise.inject.Instance
import java.time.Clock
import java.util.UUID

/**
 * Implements [UserCredentialAdminPort] in `features.auth.infrastructure` so
 * `features.users` never imports `features.auth` (`ARCH004` / `ARCH005`).
 */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class AuthUserCredentialBridge(
    private val credentials: UserCredentialRepository,
    private val passwordHasher: PasswordHasher,
    private val sessionsInstance: Instance<AuthSessionRepository>,
    private val clockInstance: Instance<Clock>,
) : UserCredentialAdminPort {
    override fun hasCredentials(userId: UUID): Boolean = credentials.findByUserId(userId) != null

    override fun hasCredentialsByUserIds(userIds: Set<UUID>): Set<UUID> = credentials.findExistingUserIds(userIds)

    override fun validateInitialPassword(rawPassword: String) {
        if (!isValidInitialPassword(rawPassword)) {
            throw UserInvalidPasswordException()
        }
    }

    override fun provisionInitialPassword(
        userId: UUID,
        rawPassword: String,
    ) {
        val hash = hashOrThrow(rawPassword)
        credentials.upsertPasswordHash(userId, hash)
    }

    override fun resetPassword(
        userId: UUID,
        rawPassword: String,
    ) {
        val hash = hashOrThrow(rawPassword)
        credentials.upsertPasswordHash(userId, hash)
    }

    override fun revokeAllSessions(userId: UUID) {
        if (!sessionsInstance.isResolvable) return
        val now = if (clockInstance.isResolvable) clockInstance.get().instant() else Clock.systemUTC().instant()
        sessionsInstance.get().revokeActiveByUserId(userId, excludeSessionId = null, now = now)
    }

    private fun hashOrThrow(rawPassword: String): String =
        try {
            passwordHasher.hashInitialPassword(rawPassword)
        } catch (_: InvalidInitialPasswordException) {
            throw UserInvalidPasswordException()
        }
}

/** Exposes non-secret Web session policy and active session counts to `GET /admin/system/overview`. */
@ApplicationScoped
@IfBuildProperty(name = "app.persistence.mongodb.enabled", stringValue = "true")
class DefaultSystemAuthOverviewProvider(
    private val webAuthPolicy: WebAuthPolicy,
    private val sessionsInstance: Instance<AuthSessionRepository>,
    private val clockInstance: Instance<Clock>,
) : SystemAuthOverviewProvider {
    override fun read(): SystemAuthOverview {
        val counts =
            if (sessionsInstance.isResolvable) {
                val now = if (clockInstance.isResolvable) clockInstance.get().instant() else Clock.systemUTC().instant()
                sessionsInstance.get().countActiveByChannel(now)
            } else {
                emptyMap()
            }
        val mobile = counts[AuthSessionChannel.MOBILE] ?: 0L
        val web = counts[AuthSessionChannel.WEB] ?: 0L
        return SystemAuthOverview(
            webAuthEnabled = webAuthPolicy.enabled,
            webSessionPolicy =
                WebSessionPolicySummary(
                    accessTokenTtlSeconds = webAuthPolicy.accessTokenTtlSeconds,
                    idleTimeoutSeconds = webAuthPolicy.sessionPolicy.idleTtlSeconds,
                    absoluteTimeoutSeconds = webAuthPolicy.sessionPolicy.absoluteTtlSeconds,
                    maxActiveSessions = webAuthPolicy.maxActiveSessions,
                ),
            activeSessions =
                SystemSessionCounts(
                    total = mobile + web,
                    mobile = mobile,
                    web = web,
                ),
        )
    }
}
