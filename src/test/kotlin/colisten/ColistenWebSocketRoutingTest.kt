package com.example.colisten

import com.example.configureSerialization
import com.example.database.AuthSessions
import com.example.database.Friendships
import com.example.database.Users
import com.example.database.UserPresence
import com.example.utils.sha256Hex
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import io.ktor.websocket.*
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.transactions.transaction
import java.util.UUID
import kotlin.test.*

class ColistenWebSocketRoutingTest {
    private data class Accounts(val owner: Int, val guest: Int, val outsider: Int)

    private fun accounts(): Accounts {
        Database.connect("jdbc:h2:mem:colisten_${UUID.randomUUID()};MODE=PostgreSQL;DB_CLOSE_DELAY=-1", driver = "org.h2.Driver")
        return transaction {
            SchemaUtils.create(Users, AuthSessions, Friendships, UserPresence)
            fun user(name: String): Int {
                val id = Users.insert { it[nickname] = name; it[passwordHash] = "unused" }[Users.id]
                AuthSessions.insert { it[userId] = id; it[tokenHash] = sha256Hex("$name-token") }
                return id.toInt()
            }
            val owner = user("owner")
            val guest = user("guest")
            val outsider = user("outsider")
            Friendships.insert { it[userLow] = owner.toLong(); it[userHigh] = guest.toLong() }
            Accounts(owner, guest, outsider)
        }
    }

    private fun ApplicationTestBuilder.colistenApplication() = application {
        configureSerialization()
        configureColistenRouting()
        configureColistenWebSocket()
    }

    private suspend fun HttpClient.createRoom(open: Boolean = true): String {
        val response = post("/colisten/room") {
            bearerAuth("owner-token")
            contentType(ContentType.Application.Json)
            setBody("""{"isOpen":$open,"trackId":1,"trackKey":"srv:1","positionSeconds":10.0,"playing":true,"queueTrackKeys":["srv:1","srv:2"],"controlPauseHostOnly":false,"controlSeekHostOnly":true}""")
        }
        assertEquals(HttpStatusCode.OK, response.status)
        return Json.parseToJsonElement(response.bodyAsText()).jsonObject.getValue("roomId").jsonPrimitive.content
    }

    private suspend fun DefaultWebSocketSession.receiveType(type: String): JsonObject = withTimeout(5000) {
        while (true) {
            val frame = incoming.receive()
            if (frame is Frame.Text) {
                val message = Json.parseToJsonElement(frame.readText()).jsonObject
                if (message["type"]?.jsonPrimitive?.content == type) return@withTimeout message
            }
        }
        @Suppress("UNREACHABLE_CODE") error("No message")
    }

    @Test fun broadcastsReachGuestsAndMobileGuestCommandsReachTheHost() = testApplication {
        accounts()
        colistenApplication()
        val ws = createClient { install(ClientWebSockets) }
        val id = client.createRoom()
        val owner = ws.webSocketSession { url("/ws/room/$id?token=owner-token") }
        val guest = ws.webSocketSession { url("/ws/room/$id?token=guest-token") }
        try {
            val initial = guest.receiveType("state")
            assertEquals(false, initial.getValue("controlPauseHostOnly").jsonPrimitive.boolean)
            assertEquals(true, initial.getValue("controlSeekHostOnly").jsonPrimitive.boolean)
            owner.send(Frame.Text("""{"type":"host_state","position":14.0,"playing":false,"queueTrackKeys":["srv:1","srv:2"]}"""))
            val paused = guest.receiveType("state")
            assertFalse(paused.getValue("playing").jsonPrimitive.boolean)
            assertEquals(14.0, paused.getValue("positionSeconds").jsonPrimitive.double)

            guest.send(Frame.Text("""{"type":"command","commandId":"mobile:1","senderSessionId":"mobile","senderSeq":1,"playing":true,"position":999.0}"""))
            val remote = owner.receiveType("remote_command")
            assertTrue(remote.getValue("playing").jsonPrimitive.boolean)
            assertEquals(JsonNull, remote["position"])
            assertEquals("forwarded", guest.receiveType("command_ack").getValue("status").jsonPrimitive.content)
            owner.send(Frame.Text("""{"type":"host_state","position":14.5,"playing":true,"explicitAction":true}"""))
            assertTrue(guest.receiveType("state").getValue("playing").jsonPrimitive.boolean)

            guest.send(Frame.Text("""{"type":"ping","clientTimeMs":12345}"""))
            val pong = guest.receiveType("pong")
            assertEquals(12345L, pong.getValue("clientTimeMs").jsonPrimitive.long)
            assertTrue(pong.getValue("serverTimeMs").jsonPrimitive.long > 12345L)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id); owner.close(); guest.close() }
    }

    @Test fun explicitHostLeaveImmediatelyClosesTheRoomAndGuestSocket() = testApplication {
        accounts()
        colistenApplication()
        val ws = createClient { install(ClientWebSockets) }
        val id = client.createRoom()
        val owner = ws.webSocketSession { url("/ws/room/$id?token=owner-token") }
        val guest = ws.webSocketSession { url("/ws/room/$id?token=guest-token") }
        try {
            guest.receiveType("state")
            owner.send(Frame.Text("""{"type":"leave"}"""))
            guest.receiveType("room_closed")
            assertNotNull(withTimeout(5000) { guest.closeReason.await() })
            assertNull(ColistenRoomManager.getState(id))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id); owner.close(); guest.close() }
    }

    @Test fun replacementAndKickCloseSocketsAndRevokeRestWrites() = testApplication {
        val users = accounts()
        colistenApplication()
        val ws = createClient { install(ClientWebSockets) }
        val id = client.createRoom()
        val owner = ws.webSocketSession { url("/ws/room/$id?token=owner-token") }
        val oldGuest = ws.webSocketSession { url("/ws/room/$id?token=guest-token") }
        oldGuest.receiveType("state")
        val guest = ws.webSocketSession { url("/ws/room/$id?token=guest-token") }
        try {
            guest.receiveType("state")
            oldGuest.receiveType("replaced")
            assertNotNull(withTimeout(5000) { oldGuest.closeReason.await() })
            owner.send(Frame.Text("""{"type":"kick","targetUserId":${users.guest}}"""))
            guest.receiveType("kicked")
            assertNotNull(withTimeout(5000) { guest.closeReason.await() })
            val denied = client.post("/colisten/room/$id/host-state") {
                bearerAuth("guest-token"); contentType(ContentType.Application.Json)
                setBody("""{"type":"host_state","playing":false}""")
            }
            assertEquals(HttpStatusCode.Forbidden, denied.status)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id); owner.close(); oldGuest.close(); guest.close() }
    }

    @Test fun privateFriendCanFetchBeforeJoiningAndOutsiderCannot() = testApplication {
        accounts()
        colistenApplication()
        val id = client.createRoom(open = false)
        try {
            assertEquals(HttpStatusCode.OK, client.get("/colisten/room/$id") { bearerAuth("guest-token") }.status)
            assertEquals(HttpStatusCode.Forbidden, client.get("/colisten/room/$id") { bearerAuth("outsider-token") }.status)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/colisten/room/$id").status)
            assertEquals(HttpStatusCode.Forbidden, client.post("/colisten/room/$id/leave") { bearerAuth("outsider-token") }.status)
            assertEquals(HttpStatusCode.NoContent, client.post("/colisten/room/$id/leave") { bearerAuth("owner-token") }.status)
            assertNull(ColistenRoomManager.getState(id))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }
}
