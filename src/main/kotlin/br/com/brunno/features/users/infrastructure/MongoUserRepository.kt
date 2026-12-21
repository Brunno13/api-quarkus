package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserRepository
import com.mongodb.MongoException
import com.mongodb.client.model.Filters
import com.mongodb.client.model.Updates
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.mongodb.panache.kotlin.PanacheMongoRepositoryBase
import jakarta.enterprise.context.ApplicationScoped
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class MongoUserRepository :
    UserRepository,
    PanacheMongoRepositoryBase<MongoUserDocument, String> {
    override fun findById(id: UUID): User? =
        findById(id.toString())
            ?.let(MongoUserMapper::toDomain)

    override fun findByEmail(email: String): User? =
        find("email", UserEmail.normalize(email))
            .firstResult()
            ?.let(MongoUserMapper::toDomain)

    override fun create(user: User): User {
        val document = MongoUserMapper.toDocument(user)

        try {
            persist(document)
        } catch (error: MongoException) {
            val isDuplicateEmail =
                error.code == 11000 &&
                    error.message.orEmpty().contains(
                        "ux_users_email",
                    )

            if (isDuplicateEmail) {
                throw UserEmailAlreadyExistsException(error)
            }

            throw error
        }

        return MongoUserMapper.toDomain(document)
    }

    override fun updateName(
        id: UUID,
        name: String,
    ): Boolean =
        mongoCollection()
            .updateOne(
                Filters.eq(ID_FIELD, id.toString()),
                Updates.set(NAME_FIELD, name),
            ).matchedCount == 1L

    override fun updateAvatar(
        id: UUID,
        expectedKey: String?,
        avatar: UserAvatar?,
    ): Boolean {
        // `{avatar: null}` also matches documents where the field is absent.
        val expectedCondition =
            if (expectedKey == null) {
                Filters.eq(AVATAR_FIELD, null)
            } else {
                Filters.eq("$AVATAR_FIELD.$AVATAR_KEY_FIELD", expectedKey)
            }
        val update =
            if (avatar == null) {
                Updates.unset(AVATAR_FIELD)
            } else {
                Updates.set(AVATAR_FIELD, MongoUserMapper.toAvatarDocument(avatar))
            }

        return mongoCollection()
            .updateOne(
                Filters.and(Filters.eq(ID_FIELD, id.toString()), expectedCondition),
                update,
            ).matchedCount == 1L
    }

    private companion object {
        const val ID_FIELD = "_id"
        const val NAME_FIELD = "name"
        const val AVATAR_FIELD = "avatar"
        const val AVATAR_KEY_FIELD = "key"
    }
}
