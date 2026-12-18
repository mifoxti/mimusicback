package com.example.colisten

import com.example.database.AuthSessions
import com.example.database.Friendships
import com.example.utils.sha256Hex
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import kotlin.time.Duration.Companion.seconds

internal suspend fun areColistenFriends(a: Long, b: Long): Boolean {
    val (l, h) = if (a < b) a to b else b to a
    return newSuspendedTransaction {
        Friendships.selectAll().where {
            (Friendships.userLow eq l) and (Friendships.userHigh eq h)
        }.any()
    }
}

fun Application.configureColistenWebSocket() {
    install(WebSockets) {
        pingPeriod = 20.seconds
        timeout = 20.seconds
        maxFrameSize = 256 * 1024L
    }
    routing {
        webSocket("/ws/room/{roomId}") {
            val roomId = call.parameters["roomId"] ?: return@webSocket close(
                CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Missing roomId"))
            val token = call.request.queryParameters["token"]
            if (token.isNullOrBlank()) return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Missing token"))
            val userId = newSuspendedTransaction {
                AuthSessions.selectAll().where { AuthSessions.tokenHash eq sha256Hex(token) }
                    .firstOrNull()?.get(AuthSessions.userId)?.toInt()
            } ?: return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Invalid token"))
            val state = ColistenRoomManager.getState(roomId)
                ?: return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Room not found"))
            if (userId != state.ownerId && !state.isOpen && !areColistenFriends(userId.toLong(), state.ownerId.toLong())) {
                return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Only friends can join"))
            }
            val connectionId = java.util.UUID.randomUUID().toString()
            val joined = ColistenRoomManager.joinRoom(roomId, userId, connectionId,
                close = { close(CloseReason(CloseReason.Codes.NORMAL, "Room connection ended")) },
            ) { payload -> send(Frame.Text(payload)) }
                ?: return@webSocket close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Room not found"))
            try {
                broadcast(roomId, joined)
                for (frame in incoming) {
                    if (frame !is Frame.Text) continue
                    val message = parseClientMessage(frame.readText()) ?: continue
                    if (!ColistenRoomManager.isCurrentConnection(roomId, userId, connectionId)) {
                        close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Connection replaced or removed"))
                        break
                    }
                    when (message.type) {
                        "ping" -> send(Frame.Text(pongToJson(message.clientTimeMs)))
                        "request_state" -> ColistenRoomManager.snapshot(roomId)?.let { send(Frame.Text(stateToJson(it))) }
                        "leave" -> {
                            val current = ColistenRoomManager.getState(roomId)
                            if (current?.ownerId == userId) {
                                ColistenRoomManager.dismissRoomAsOwner(roomId, connectionId)
                            } else {
                                ColistenRoomManager.leaveRoom(roomId, userId, connectionId)?.let { broadcast(roomId, it) }
                                close(CloseReason(CloseReason.Codes.NORMAL, "Left room"))
                            }
                            break
                        }
                        "update_settings" -> updateColistenSettings(roomId, userId, message, connectionId)?.let { broadcast(roomId, it) }
                        "kick" -> message.targetUserId?.let { target ->
                            ColistenRoomManager.kickParticipant(roomId, userId, target, connectionId)?.let { broadcast(roomId, it) }
                        }
                        "host_state", "command" -> {
                            val result = processColistenPlayback(roomId, userId, message, connectionId)
                            var status = result.status
                            if (result.remoteCommand != null) {
                                val sent = ColistenRoomManager.sendToUser(roomId, result.state!!.ownerId,
                                    clientMessageToJson(result.remoteCommand))
                                if (!sent) status = "host_unavailable"
                            }
                            // Legacy mobile snapshots did not expect an ack.
                            if (message.type == "command" || message.commandId != null) {
                                send(Frame.Text(ackToJson(ColistenCommandAck(
                                    commandId = message.commandId, status = status,
                                    stateVersion = result.state?.stateVersion ?: 0L,
                                    state = if (result.remoteCommand == null) result.state else null,
                                ))))
                            }
                            if (status == "applied" && result.state != null) broadcast(roomId, result.state)
                        }
                    }
                }
            } finally {
                val current = ColistenRoomManager.getState(roomId)
                if (current?.ownerId == userId) {
                    ColistenRoomManager.markOwnerDisconnected(roomId, userId, connectionId)?.let { broadcast(roomId, it) }
                } else {
                    ColistenRoomManager.leaveRoom(roomId, userId, connectionId)?.let { broadcast(roomId, it) }
                }
            }
        }
    }
}

private suspend fun broadcast(roomId: String, state: RoomState) {
    ColistenRoomManager.broadcast(roomId, stateToJson(state))
}
