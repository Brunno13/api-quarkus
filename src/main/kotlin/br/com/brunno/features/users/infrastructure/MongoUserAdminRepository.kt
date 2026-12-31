package br.com.brunno.features.users.infrastructure

import br.com.brunno.features.users.domain.User
import br.com.brunno.features.users.domain.UserAdminPage
import br.com.brunno.features.users.domain.UserAdminQuery
import br.com.brunno.features.users.domain.UserAdminRepository
import br.com.brunno.features.users.domain.UserEmail
import br.com.brunno.features.users.domain.UserEmailAlreadyExistsException
import br.com.brunno.features.users.domain.UserRole
import com.mongodb.MongoException
import com.mongodb.client.model.Filters
import com.mongodb.client.model.FindOneAndUpdateOptions
import com.mongodb.client.model.ReturnDocument
import com.mongodb.client.model.Sorts
import com.mongodb.client.model.Updates
import io.quarkus.arc.properties.IfBuildProperty
import io.quarkus.mongodb.panache.kotlin.PanacheMongoRepositoryBase
import jakarta.enterprise.context.ApplicationScoped
import org.bson.conversions.Bson
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.regex.Pattern

internal const val DUPLICATE_KEY_CODE = 11000

internal fun isDuplicateUserEmail(error: MongoException): Boolean =
    error.code == DUPLICATE_KEY_CODE &&
        error.message.orEmpty().contains("ux_users_email")

internal fun PanacheMongoRepositoryBase<MongoUserDocument, String>.updateUserDocument(
    filter: Bson,
    change: Bson,
): User? =
    mongoCollection()
        .findOneAndUpdate(
            filter,
            change,
            FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER),
        )?.let(MongoUserMapper::toDomain)

@ApplicationScoped
@IfBuildProperty(
    name = "app.persistence.mongodb.enabled",
    stringValue = "true",
)
class MongoUserAdminRepository :
    UserAdminRepository,
    PanacheMongoRepositoryBase<MongoUserDocument, String> {
    override fun findPage(query: UserAdminQuery): UserAdminPage {
        val conditions = mutableListOf<Bson>()
        query.search
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.take(UserAdminQuery.MAX_SEARCH_LENGTH)
            ?.let { term ->
                // Escape regex metacharacters completely to prevent ReDoS / regex injection.
                val safePattern = Pattern.compile(Pattern.quote(term), Pattern.CASE_INSENSITIVE)
                conditions +=
                    Filters.or(
                        Filters.regex(MongoUserRepository.NAME_FIELD, safePattern),
                        Filters.regex(MongoUserRepository.EMAIL_FIELD, safePattern),
                    )
            }
        query.role?.let { conditions += Filters.eq(MongoUserRepository.ROLES_FIELD, it.name) }
        query.enabled?.let { enabled ->
            conditions +=
                if (enabled) {
                    Filters.ne(MongoUserRepository.ENABLED_FIELD, false)
                } else {
                    Filters.eq(MongoUserRepository.ENABLED_FIELD, false)
                }
        }
        val filter = if (conditions.isEmpty()) Filters.empty() else Filters.and(conditions)
        val total = mongoCollection().countDocuments(filter)
        val skipLong = query.page.toLong() * query.size.toLong()
        if (skipLong >= total || skipLong > Int.MAX_VALUE) {
            return UserAdminPage(items = emptyList(), totalItems = total)
        }
        val items =
            mongoCollection()
                .find(filter)
                .sort(Sorts.ascending(MongoUserRepository.EMAIL_FIELD, MongoUserRepository.ID_FIELD))
                .skip(skipLong.toInt())
                .limit(query.size)
                .map(MongoUserMapper::toDomain)
                .toList()
        return UserAdminPage(items = items, totalItems = total)
    }

    override fun findByIds(ids: Set<UUID>): Map<UUID, User> {
        if (ids.isEmpty()) return emptyMap()
        return mongoCollection()
            .find(Filters.`in`(MongoUserRepository.ID_FIELD, ids.map { it.toString() }))
            .map(MongoUserMapper::toDomain)
            .associateBy { it.id }
    }

    override fun update(
        id: UUID,
        name: String,
        email: String,
        roles: Set<UserRole>,
    ): User? {
        val normalized = UserEmail.normalize(email)
        return try {
            updateUserDocument(
                Filters.eq(MongoUserRepository.ID_FIELD, id.toString()),
                Updates.combine(
                    Updates.set(MongoUserRepository.NAME_FIELD, name),
                    Updates.set(MongoUserRepository.EMAIL_FIELD, normalized),
                    Updates.set(MongoUserRepository.ROLES_FIELD, roles.map { it.name }.sorted()),
                ),
            )
        } catch (error: MongoException) {
            if (isDuplicateUserEmail(error)) {
                throw UserEmailAlreadyExistsException(error)
            }
            throw error
        }
    }

    override fun updateEnabled(
        id: UUID,
        enabled: Boolean,
    ): User? =
        updateUserDocument(
            Filters.eq(MongoUserRepository.ID_FIELD, id.toString()),
            Updates.set(MongoUserRepository.ENABLED_FIELD, enabled),
        )

    override fun recordLastLogin(
        id: UUID,
        at: Instant,
    ) {
        mongoCollection().updateOne(
            Filters.eq(MongoUserRepository.ID_FIELD, id.toString()),
            Updates.set(MongoUserRepository.LAST_LOGIN_AT_FIELD, Date.from(at)),
        )
    }

    override fun countAll(): Long = mongoCollection().countDocuments()

    override fun countActive(): Long {
        val filter = Filters.ne(MongoUserRepository.ENABLED_FIELD, false)
        return mongoCollection().countDocuments(filter)
    }

    override fun countActiveAdmins(): Long =
        mongoCollection().countDocuments(
            Filters.and(
                Filters.eq(MongoUserRepository.ROLES_FIELD, UserRole.ADMIN.name),
                Filters.ne(MongoUserRepository.ENABLED_FIELD, false),
            ),
        )
}
