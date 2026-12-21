package br.com.brunno.features.users.api.dto

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import java.util.UUID

data class AvatarMetadataResponse(
    val contentType: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val updatedAt: String,
) {
    companion object {
        fun from(avatar: UserAvatar): AvatarMetadataResponse =
            AvatarMetadataResponse(
                contentType = avatar.contentType,
                sizeBytes = avatar.sizeBytes,
                width = avatar.width,
                height = avatar.height,
                updatedAt = avatar.updatedAt.toString(),
            )
    }
}

data class ProfileResponse(
    val id: UUID,
    val name: String,
    val email: String,
    val avatar: AvatarMetadataResponse?,
) {
    companion object {
        fun from(user: User): ProfileResponse =
            ProfileResponse(
                id = user.id,
                name = user.name,
                email = user.email,
                avatar = user.avatar?.let(AvatarMetadataResponse::from),
            )
    }
}
