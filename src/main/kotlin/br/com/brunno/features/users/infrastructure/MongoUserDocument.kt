package br.com.brunno.features.users.infrastructure

import io.quarkus.mongodb.panache.common.MongoEntity
import org.bson.codecs.pojo.annotations.BsonId
import java.util.Date

class MongoUserAvatarDocument {
    var key: String = ""

    var contentType: String = ""

    var sizeBytes: Long = 0

    var width: Int = 0

    var height: Int = 0

    /** ISO-8601 UTC instant, stored as text to avoid codec surprises in POJO mapping. */
    var updatedAt: String = ""
}

@MongoEntity(collection = "users")
class MongoUserDocument {
    @field:BsonId
    var id: String? = null

    var name: String = ""

    var email: String = ""

    var roles: List<String> = emptyList()

    var avatar: MongoUserAvatarDocument? = null

    /** Null in legacy documents created before AQK-32; interpreted as `true`. */
    var enabled: Boolean? = null

    /** Null in legacy documents created before AQK-32. */
    var createdAt: Date? = null

    /** Updated on successful logins after AQK-32; null if never logged in since then. */
    var lastLoginAt: Date? = null
}
