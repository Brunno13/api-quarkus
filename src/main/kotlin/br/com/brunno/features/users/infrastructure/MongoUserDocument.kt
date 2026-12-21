package br.com.brunno.features.users.infrastructure

import io.quarkus.mongodb.panache.common.MongoEntity
import org.bson.codecs.pojo.annotations.BsonId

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
}
