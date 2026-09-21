package com.example.auth

import com.example.configureSerialization
import com.example.database.AuthSessions
import com.example.database.TrackLikes
import com.example.database.Tracks
import com.example.database.UserPresence
import com.example.database.Users
import com.example.features.likes.configureLikeRouting
import com.example.features.login.configureLoginRouting
import com.example.utils.currentUserId
import com.example.utils.sha256Hex
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class BrowserSessionRoutingTest {
    private fun databaseWithUsers(): Pair<Long, Long> {
        Database.connect(
            "jdbc:h2:mem:browser_${UUID.randomUUID()};MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            driver = "org.h2.Driver",
        )
        return transaction {
            SchemaUtils.create(Users, AuthSessions, UserPresence, Tracks, TrackLikes)
            val password = PasswordHash.hash("test-password")
            val owner = Users.insert {
                it[nickname] = "owner"
                it[passwordHash] = password
            }[Users.id]
            val other = Users.insert {
                it[nickname] = "other"
                it[passwordHash] = password
            }[Users.id]
            owner to other
        }
    }

    @Test
    fun browserLoginKeepsTheExistingDeviceSessionValid() = testApplication {
        val (owner, _) = databaseWithUsers()
        application {
            configureSerialization()
            configureLoginRouting()
            routing {
                get("/test-session") {
                    val uid = call.currentUserId()
                    if (uid == null) call.respond(HttpStatusCode.Unauthorized)
                    else call.respondText(uid.toString())
                }
            }
        }
        suspend fun signIn(): String {
            val response = client.post("/login") {
                contentType(ContentType.Application.Json)
                setBody("""{"login":"owner","password":"test-password"}""")
            }
            assertEquals(HttpStatusCode.OK, response.status)
            return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("token").jsonPrimitive.content
        }
        val androidToken = signIn()
        val browserToken = signIn()
        assertNotEquals(androidToken, browserToken)
        for (token in listOf(androidToken, browserToken)) {
            val response = client.get("/test-session") { bearerAuth(token) }
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals(owner.toString(), response.bodyAsText())
        }
        assertEquals(2L, transaction { AuthSessions.selectAll().count() })
        assertEquals(HttpStatusCode.Unauthorized, client.post("/logout").status)
        assertEquals(HttpStatusCode.NoContent, client.post("/logout") { bearerAuth(browserToken) }.status)
        assertEquals(HttpStatusCode.Unauthorized, client.get("/test-session") { bearerAuth(browserToken) }.status)
        assertEquals(HttpStatusCode.OK, client.get("/test-session") { bearerAuth(androidToken) }.status)
        assertEquals(1L, transaction { AuthSessions.selectAll().count() })
    }

    @Test
    fun onlyAuthenticatedOwnerCanToggleTheirLikes() = testApplication {
        val (owner, other) = databaseWithUsers()
        val token = "owner-test-token"
        val trackId = transaction {
            AuthSessions.insert {
                it[userId] = owner
                it[tokenHash] = sha256Hex(token)
            }
            Tracks.insert {
                it[uploaderUserId] = other
                it[title] = "Test track"
            }[Tracks.id]
        }
        application {
            configureSerialization()
            configureLikeRouting()
        }
        suspend fun toggle(userId: Long, authToken: String? = token) = client.post("/tracks/$trackId/like") {
            contentType(ContentType.Application.Json)
            if (authToken != null) bearerAuth(authToken)
            setBody("""{"userId":$userId}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, toggle(other, authToken = null).status)
        assertEquals(HttpStatusCode.Forbidden, toggle(other).status)
        assertEquals(0L, transaction { TrackLikes.selectAll().count() })

        assertEquals(HttpStatusCode.OK, toggle(owner).status)
        assertEquals(owner, transaction { TrackLikes.selectAll().single()[TrackLikes.userId] })
        assertEquals("""{"status":true}""", client.get("/tracks/$trackId/like?userId=$owner").bodyAsText())
        assertEquals(HttpStatusCode.OK, toggle(owner).status)
        assertEquals(0L, transaction { TrackLikes.selectAll().count() })
    }
}
