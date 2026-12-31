package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserRole
import java.time.Instant
import java.util.Date
import java.util.UUID

object MongoUserMapper {
    fun toDocument(user: User): MongoUserDocument =
        MongoUserDocument().apply {
            id = user.id.toString()
            name = user.name
            email = UserEmail.normalize(user.email)
            roles = user.roles.map { it.name }.sorted()
            avatar = user.avatar?.let(::toAvatarDocument)
            enabled = user.enabled
            createdAt = user.createdAt?.let(Date::from)
            lastLoginAt = user.lastLoginAt?.let(Date::from)
        }

    fun toAvatarDocument(avatar: UserAvatar): MongoUserAvatarDocument =
        MongoUserAvatarDocument().apply {
            key = avatar.key
            contentType = avatar.contentType
            sizeBytes = avatar.sizeBytes
            width = avatar.width
            height = avatar.height
            updatedAt = avatar.updatedAt.toString()
        }

    fun toDomain(document: MongoUserDocument): User {
        val id =
            requireNotNull(document.id) {
                "MongoDB user document ID cannot be null"
            }

        return User(
            id = UUID.fromString(id),
            name = document.name,
            email = document.email,
            roles =
                document.roles
                    .map(UserRole::valueOf)
                    .toSet(),
            avatar = document.avatar?.let(::toAvatarDomain),
            enabled = document.enabled ?: true,
            createdAt = document.createdAt?.toInstant(),
            lastLoginAt = document.lastLoginAt?.toInstant(),
        )
    }

    private fun toAvatarDomain(document: MongoUserAvatarDocument): UserAvatar =
        UserAvatar(
            key = document.key,
            contentType = document.contentType,
            sizeBytes = document.sizeBytes,
            width = document.width,
            height = document.height,
            updatedAt = Instant.parse(document.updatedAt),
        )
}
