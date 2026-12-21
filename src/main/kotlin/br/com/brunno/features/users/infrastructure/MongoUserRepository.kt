package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAvatar
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserProfileRepository
import com.mongodb.MongoException
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Updates
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.mongodb.panache.kotlin.PanacheMongoRepositoryBase
import jakarta.enterprise.context.ApplicationScoped
import org.bson.conversions.Bson
import java.util.UUID

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class MongoUserRepository :
    UserProfileRepository,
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

    private fun updateProfile(
        filter: Bson,
        change: Bson,
    ): User? =
        mongoCollection()
            .findOneAndUpdate(
                filter,
                change,
                FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
            )?.let(MongoUserMapper::toDomain)

    override fun updateName(
        id: UUID,
        name: String,
    ): User? = updateProfile(Filters.eq(ID_FIELD, id.toString()), Updates.set(NAME_FIELD, name))

    override fun reserveAvatar(
        id: UUID,
        key: String,
    ): Boolean =
        mongoCollection()
            .updateOne(
                Filters.and(Filters.eq(ID_FIELD, id.toString()), Filters.eq(UPLOAD, null)),
                Updates.combine(
                    Updates.set(UPLOAD, key),
                    Updates.set(
                        DEADLINE,
                        java.util.Date.from(
                            java.time.Instant
                                .now()
                                .plusSeconds(UPLOAD_TIMEOUT_SECONDS),
                        ),
                    ),
                ),
            ).matchedCount == 1L

    override fun retireAvatar(
        id: UUID,
        key: String,
    ): Boolean {
        val owner = Filters.and(Filters.eq(ID_FIELD, id.toString()), Filters.ne(ACTIVE, key))
        // Only one of retirement and activation can consume this reservation.
        val retired =
            mongoCollection().updateOne(
                Filters.and(owner, Filters.eq(UPLOAD, key)),
                Updates.combine(clearUpload(), Updates.addToSet(PENDING, key)),
            )
        return retired.matchedCount == 1L ||
            mongoCollection().countDocuments(Filters.and(owner, Filters.eq(PENDING, key))) == 1L
    }

    override fun acknowledgeDeletion(
        id: UUID,
        key: String,
    ) {
        mongoCollection().updateOne(Filters.eq(ID_FIELD, id.toString()), Updates.pull(PENDING, key))
    }

    private fun clearUpload() = Updates.combine(Updates.unset(UPLOAD), Updates.unset(DEADLINE))

    override fun updateAvatar(
        id: UUID,
        expectedKey: String?,
        avatar: UserAvatar?,
    ): User? {
        // `{avatar: null}` also matches documents where the field is absent.
        val expectedCondition =
            if (expectedKey == null) {
                Filters.eq(AVATAR_FIELD, null)
            } else {
                Filters.eq("$AVATAR_FIELD.$AVATAR_KEY_FIELD", expectedKey)
            }
        val filters = mutableListOf(Filters.eq(ID_FIELD, id.toString()), expectedCondition)
        val changes = mutableListOf<Bson>()
        if (avatar == null) {
            changes.add(Updates.unset(AVATAR_FIELD))
        } else {
            filters.add(Filters.eq(UPLOAD, avatar.key))
            changes.add(clearUpload())
            changes.add(Updates.set(AVATAR_FIELD, MongoUserMapper.toAvatarDocument(avatar)))
        }
        if (expectedKey != null) changes.add(Updates.addToSet(PENDING, expectedKey))
        return updateProfile(Filters.and(filters), Updates.combine(changes))
    }

    companion object {
        const val UPLOAD = "avatarUpload"
        const val DEADLINE = "avatarUploadDeadline"
        const val PENDING = "avatarDeletes"
        private const val ACTIVE = "avatar.key"
        private const val UPLOAD_TIMEOUT_SECONDS = 300L
        const val ID_FIELD = "_id"
        const val NAME_FIELD = "name"
        const val AVATAR_FIELD = "avatar"
        const val AVATAR_KEY_FIELD = "key"
    }
}
