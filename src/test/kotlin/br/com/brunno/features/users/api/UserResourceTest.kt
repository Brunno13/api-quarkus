package br.com.brunno.features.users.api

import br.com.brunno.support.TestUserRepository
import br.com.brunno.support.UsersApiTestProfile
import io.quarkus.test.junit.QuarkusTest
import io.quarkus.test.junit.TestProfile
import io.quarkus.test.security.TestSecurity
import io.restassured.RestAssured.given
import io.smallrye.jwt.build.Jwt
import org.hamcrest.Matchers.equalTo
import org.hamcrest.Matchers.notNullValue
import org.junit.jupiter.api.Test
import java.util.UUID

@QuarkusTest
@TestProfile(UsersApiTestProfile::class)
class UserResourceTest {
    private fun adminJwt(): String =
        Jwt
            .issuer("api-quarkus")
            .subject("00000000-0000-0000-0000-000000000099")
            .upn("test-admin@example.com")
            .groups(setOf("ADMIN"))
            .sign()

    @Test
    fun `unauthenticated request returns HTTP 401`() {
        val id = UUID.randomUUID()

        given()
            .`when`()
            .get("/users/$id")
            .then()
            .statusCode(401)
    }

    @Test
    @TestSecurity(
        user = "regular-user",
        roles = ["USER"],
    )
    fun `user without ADMIN role returns HTTP 403`() {
        val id = UUID.randomUUID()

        given()
            .`when`()
            .get("/users/$id")
            .then()
            .statusCode(403)
    }

    @Test
    @TestSecurity(
        user = "admin",
        roles = ["ADMIN"],
    )
    fun `admin retrieves existing user with HTTP 200`() {
        val user = TestUserRepository.EXISTING_USER

        given()
            .`when`()
            .get("/users/${user.id}")
            .then()
            .statusCode(200)
            .body(
                "id",
                equalTo(user.id.toString()),
                "name",
                equalTo(user.name),
                "email",
                equalTo(user.email),
            )
    }

    @Test
    @TestSecurity(
        user = "admin",
        roles = ["ADMIN"],
    )
    fun `admin receives HTTP 404 when user does not exist`() {
        val unknownId =
            UUID.fromString(
                "00000000-0000-0000-0000-000000000002",
            )

        given()
            .`when`()
            .get("/users/$unknownId")
            .then()
            .statusCode(404)
    }

    @Test
    fun `unauthenticated create returns HTTP 401`() {
        given()
            .contentType("application/json")
            .body(
                """
                {
                    "name": "Example User",
                    "email": "person@example.com"
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(401)
    }

    @Test
    @TestSecurity(
        user = "regular-user",
        roles = ["USER"],
    )
    fun `user without ADMIN role cannot create users`() {
        given()
            .contentType("application/json")
            .body(
                """
                {
                    "name": "Example User",
                    "email": "person@example.com"
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(403)
    }

    @Test
    fun `admin creates user with HTTP 201`() {
        given()
            .auth()
            .oauth2(adminJwt())
            .contentType("application/json")
            .body(
                """
                {
                    "name": "  Example User  ",
                    "email": "  PERSON@EXAMPLE.COM  "
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(201)
            .header("Cache-Control", equalTo("private, no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body(
                "id",
                notNullValue(),
                "name",
                equalTo("Example User"),
                "email",
                equalTo("person@example.com"),
                "enabled",
                equalTo(true),
                "hasCredentials",
                equalTo(false),
                "createdAt",
                notNullValue(),
            )
    }

    @Test
    fun `blank user name returns HTTP 400`() {
        given()
            .auth()
            .oauth2(adminJwt())
            .contentType("application/json")
            .body(
                """
                {
                    "name": "   ",
                    "email": "person@example.com"
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(400)
    }

    @Test
    fun `blank user email returns HTTP 400`() {
        given()
            .auth()
            .oauth2(adminJwt())
            .contentType("application/json")
            .body(
                """
                {
                    "name": "Example User",
                    "email": "   "
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(400)
    }

    @Test
    fun `malformed user email returns HTTP 400`() {
        given()
            .auth()
            .oauth2(adminJwt())
            .contentType("application/json")
            .body(
                """
                {
                    "name": "Example User",
                    "email": "invalid-email"
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(400)
            .body(
                "title",
                equalTo("Bad Request"),
                "status",
                equalTo(400),
                "detail",
                equalTo("User email has an invalid format"),
            )
    }

    @Test
    fun `duplicate user email returns HTTP 409`() {
        given()
            .auth()
            .oauth2(adminJwt())
            .contentType("application/json")
            .body(
                """
                {
                    "name": "Another User",
                    "email": "existing@example.com"
                }
                """.trimIndent(),
            ).`when`()
            .post("/users")
            .then()
            .statusCode(409)
            .body(
                "title",
                equalTo("Conflict"),
                "status",
                equalTo(409),
                "detail",
                equalTo("User email already exists"),
            )
    }

    @Test
    fun `admin lists users with pagination, filters and rejects invalid pagination or control chars`() {
        val token = adminJwt()
        given()
            .auth()
            .oauth2(token)
            .get("/users?page=0&size=20&q=api-test&role=USER&enabled=true")
            .then()
            .statusCode(200)
            .header("Cache-Control", equalTo("private, no-store"))
            .header("Pragma", equalTo("no-cache"))
            .body("totalItems", equalTo(1), "totalPages", equalTo(1), "items[0].email", equalTo("api-test@example.com"))

        given()
            .auth()
            .oauth2(token)
            .get("/users?page=-1&size=20")
            .then()
            .statusCode(400)
            .body("detail", equalTo("Invalid pagination parameters"))

        given()
            .auth()
            .oauth2(token)
            .get("/users?page=0&size=101")
            .then()
            .statusCode(400)
            .body("detail", equalTo("Invalid pagination parameters"))

        given()
            .auth()
            .oauth2(token)
            .get("/users?role=INVALID")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .get("/users?enabled=maybe")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .queryParam("q", "abc\u0000def")
            .get("/users")
            .then()
            .statusCode(400)
    }

    @Test
    fun `POST users rejects null role element, blank 15-space password and oversized name`() {
        val token = adminJwt()
        val badPayloads =
            listOf(
                """{"name":"Null Role","email":"nullrole@example.com","roles":[null]}""",
                """{"name":"Blank Pwd","email":"blankpwd@example.com","initialPassword":"               "}""",
                """{"name":"${"a".repeat(101)}","email":"longname@example.com"}""",
            )
        for (payload in badPayloads) {
            given()
                .auth()
                .oauth2(token)
                .contentType("application/json")
                .body(payload)
                .post("/users")
                .then()
                .statusCode(400)
        }
        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body(
                """{"name":"One Step","email":"onestep@example.com",""" +
                    """"roles":["USER"],"initialPassword":"test-strong-initial-pass"}""",
            ).post("/users")
            .then()
            .statusCode(201)
            .body("hasCredentials", equalTo(true), "roles[0]", equalTo("USER"))
    }

    @Test
    fun `PUT users update, status and password enforce validation and safety contracts`() {
        val token = adminJwt()
        val targetId = TestUserRepository.EXISTING_USER.id

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"name":"Updated Name","email":"updated@example.com","roles":["USER"]}""")
            .put("/users/$targetId")
            .then()
            .statusCode(200)
            .body("name", equalTo("Updated Name"), "email", equalTo("updated@example.com"))

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"name":"Updated","email":"updated@example.com","roles":[null]}""")
            .put("/users/$targetId")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"enabled":false}""")
            .put("/users/$targetId/status")
            .then()
            .statusCode(200)
            .body("enabled", equalTo(false))

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{}""")
            .put("/users/$targetId/status")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"password":"test-short"}""")
            .put("/users/$targetId/password")
            .then()
            .statusCode(400)

        given()
            .auth()
            .oauth2(token)
            .contentType("application/json")
            .body("""{"password":"test-strong-reset-pass-1"}""")
            .put("/users/$targetId/password")
            .then()
            .statusCode(204)
    }
}
