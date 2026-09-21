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

private suspend fun areFriends(a: Long, b: Long): Boolean {
    val (l, h) = if (a < b) a to b else b to a
    return newSuspendedTransaction {
        Friendships.selectAll().where {
            (Friendships.userLow eq l) and (Friendships.userHigh eq h)
        }.any()
    }
}

fun Application.configureColistenWebSocket() {
    install(WebSockets)
    routing {
        webSocket("/ws/room/{roomId}") {
            val roomId = call.parameters["roomId"] ?: run {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Missing roomId"))
                return@webSocket
            }
            val token = call.request.queryParameters["token"]
            if (token.isNullOrBlank()) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Missing token"))
                return@webSocket
            }
            val userId = newSuspendedTransaction {
                AuthSessions.selectAll().where { AuthSessions.tokenHash eq sha256Hex(token) }
                    .map { it[AuthSessions.userId] }
                    .firstOrNull()
                    ?.toInt()
            }
            if (userId == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Invalid token"))
                return@webSocket
            }
            val state = ColistenRoomManager.getState(roomId)
            if (state == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Room not found"))
                return@webSocket
            }
            val uid = userId.toLong()
            val ownerId = state.ownerId.toLong()
            val isOwner = state.ownerId == userId
            val allowed = isOwner || state.isOpen || areFriends(uid, ownerId)
            if (!allowed) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Only friends can join"))
                return@webSocket
            }
            val connectionId = java.util.UUID.randomUUID().toString()
            val joinedState = ColistenRoomManager.joinRoom(roomId, userId, connectionId) { msg ->
                send(Frame.Text(msg))
            }
            if (joinedState == null) {
                close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Could not join room"))
                return@webSocket
            }
            println(
                "[colisten] WS join room=$roomId user=$userId owner=${joinedState.ownerId} participants=${joinedState.participantIds} v=${joinedState.stateVersion}",
            )
            try {
                broadcast(roomId, joinedState)
                for (frame in incoming) {
                    when (frame) {
                        is Frame.Text -> {
                            val text = frame.readText()
                            val msg = parseClientMessage(text) ?: continue
                            println(
                                "[colisten] WS recv room=$roomId user=$userId type=${msg.type} trackId=${msg.trackId} trackKey=${msg.trackKey} pos=${msg.position} playing=${msg.playing} shuffle=${msg.shuffleEnabled} repeat=${msg.repeatMode}",
                            )
                            val current = ColistenRoomManager.getState(roomId) ?: continue
                            val isOwner = userId == current.ownerId
                            val allowed = when (msg.type) {
                                "host_state" -> true
                                "command" -> true
                                "update_settings" -> isOwner
                                "kick" -> isOwner
                                else -> false
                            }
                            if (!allowed) {
                                continue
                            }
                            if (msg.type == "leave") {
                                if (isOwner) {
                                    ColistenRoomManager.dismissRoomAsOwner(roomId, connectionId)
                                } else {
                                    ColistenRoomManager.leaveRoom(roomId, userId, connectionId)
                                }
                                break
                            }
                            if (msg.type == "command") {
                                val ordering = ColistenRoomManager.acceptCommandOrdering(roomId, userId, msg)
                                if (ordering != "accepted") {
                                    val ackState = ColistenRoomManager.getState(roomId)
                                    send(Frame.Text(ackToJson(ColistenCommandAck(
                                        commandId = msg.commandId, status = ordering,
                                        stateVersion = ackState?.stateVersion ?: 0L,
                                        state = ackState,
                                    ))))
                                    continue
                                }
                            }
                            if (msg.type == "command" && isOwner &&
                                !ColistenRoomManager.shouldAcceptRemoteCommand(roomId, userId, msg)) {
                                continue
                            }
                            if (msg.type == "command" && !isOwner) {
                                val command = buildRemoteGuestCommand(roomId, msg, userId)
                                if (command != null) {
                                    val sent = ColistenRoomManager.sendToUser(
                                        roomId,
                                        current.ownerId,
                                        clientMessageToJson(command),
                                    )
                                    println(
                                        "[colisten] WS remote_command room=$roomId sender=$userId owner=${current.ownerId} sent=$sent",
                                    )
                                    send(Frame.Text(ackToJson(ColistenCommandAck(
                                        commandId = msg.commandId,
                                        status = if (sent) "forwarded" else "host_unavailable",
                                        stateVersion = current.stateVersion,
                                    ))))
                                }
                                continue
                            }
                            val updated = when (msg.type) {
                                "update_settings" -> ColistenRoomManager.updateState(roomId) {
                                    it.copy(
                                        isOpen = msg.privateRoom?.not() ?: it.isOpen,
                                        controlPauseHostOnly = msg.controlPauseHostOnly ?: it.controlPauseHostOnly,
                                        controlSeekHostOnly = msg.controlSeekHostOnly ?: it.controlSeekHostOnly,
                                        controlShuffleHostOnly = msg.controlShuffleHostOnly ?: it.controlShuffleHostOnly,
                                        controlRepeatHostOnly = msg.controlRepeatHostOnly ?: it.controlRepeatHostOnly,
                                        controlSkipHostOnly = msg.controlSkipHostOnly ?: it.controlSkipHostOnly,
                                        controlPlaylistHostOnly = msg.controlPlaylistHostOnly ?: it.controlPlaylistHostOnly,
                                    )
                                }
                                "host_state" -> applyHostStateMessage(roomId, msg, userId)
                                "command" -> applyHostStateMessage(roomId, msg, userId)
                                "kick" -> {
                                    val targetUserId = msg.targetUserId
                                    if (targetUserId == null || targetUserId == current.ownerId) {
                                        null
                                    } else {
                                        try {
                                            ColistenRoomManager.getParticipants(roomId)
                                                .firstOrNull { it.userId == targetUserId }
                                                ?.send("""{"type":"kicked","roomId":"$roomId"}""")
                                        } catch (_: Exception) {
                                        }
                                        ColistenRoomManager.leaveRoom(roomId, targetUserId)
                                    }
                                }
                                else -> null
                            }
                            if (updated != null) {
                                if (msg.type == "command") {
                                    send(Frame.Text(ackToJson(ColistenCommandAck(
                                        commandId = msg.commandId, status = "applied",
                                        stateVersion = updated.stateVersion, state = updated,
                                    ))))
                                }
                                println(
                                    "[colisten] WS updated room=$roomId v=${updated.stateVersion} trackId=${updated.trackId} trackKey=${updated.trackKey} pos=${updated.positionSeconds} playing=${updated.playing} shuffle=${updated.shuffleEnabled} repeat=${updated.repeatMode}",
                                )
                                broadcast(roomId, updated)
                            }
                        }
                        else -> {}
                    }
                }
            } finally {
                val stateBeforeLeave = ColistenRoomManager.getState(roomId)
                val isOwner = stateBeforeLeave?.ownerId == userId
                if (isOwner) {
                    val recovering = ColistenRoomManager.markOwnerDisconnected(roomId, userId, connectionId)
                    if (recovering != null) {
                        broadcast(roomId, recovering)
                        println("[colisten] WS owner disconnected; recovery window room=$roomId until=${recovering.recoverUntilMs}")
                    }
                } else {
                    val afterLeave = ColistenRoomManager.leaveRoom(roomId, userId, connectionId)
                    println("[colisten] WS leave room=$roomId user=$userId remaining=${afterLeave?.participantIds}")
                    if (afterLeave != null) {
                        broadcast(roomId, afterLeave)
                    }
                }
            }
        }
    }
}

private suspend fun broadcast(roomId: String, state: RoomState) {
    ColistenRoomManager.broadcast(roomId, stateToJson(state))
}
