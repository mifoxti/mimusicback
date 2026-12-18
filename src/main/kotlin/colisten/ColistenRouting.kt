package com.example.colisten

import com.example.database.Tracks
import com.example.database.Users
import com.example.services.insertNotificationAndPush
import com.example.utils.currentUserId
import com.example.utils.artistsDisplay
import com.example.utils.primaryArtist
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import java.time.OffsetDateTime

@Serializable
data class ColistenCreateRoomReceive(
    val isOpen: Boolean = false,
    val trackId: Int? = null,
    val trackKey: String? = null,
    val queueTrackKeys: List<String> = emptyList(),
    val positionSeconds: Double = 0.0,
    val playing: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val repeatMode: String = "off",
    val controlPauseHostOnly: Boolean = true,
    val controlSeekHostOnly: Boolean = true,
    val controlShuffleHostOnly: Boolean = true,
    val controlRepeatHostOnly: Boolean = true,
    val controlSkipHostOnly: Boolean = true,
    val controlPlaylistHostOnly: Boolean = true,
)

@Serializable
data class OpenRoomSummaryRemote(
    val roomId: String,
    val ownerId: Int,
    val ownerNickname: String,
    val trackId: Int?,
    val trackTitle: String?,
    val trackArtist: String?,
    val durationSeconds: Int? = null,
    val positionSeconds: Double,
    val playing: Boolean,
    val listenersCount: Int,
    val stateVersion: Long,
    val wallClockMs: Long,
    val serverTimeMs: Long,
)

@Serializable
data class ColistenInviteUsersReceive(
    val userIds: List<Int> = emptyList(),
)

fun Application.configureColistenRouting() {
    routing {
        post("/colisten/room") {
            val userId = call.currentUserId()?.toInt() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val body = try {
                call.receive<ColistenCreateRoomReceive>()
            } catch (_: Exception) {
                if (call.request.headers[HttpHeaders.ContentLength] == "0" || call.request.headers[HttpHeaders.ContentType] == null) {
                    ColistenCreateRoomReceive()
                } else {
                    call.respond(HttpStatusCode.BadRequest, "Invalid body")
                    return@post
                }
            }
            if (!body.positionSeconds.isFinite() || body.positionSeconds < 0.0 ||
                (body.trackId != null && body.trackId <= 0) || body.queueTrackKeys.size > 1000 ||
                (body.trackId != null && serverTrackId(body.trackKey)?.let { it != body.trackId } == true) ||
                body.queueTrackKeys.any { it.length > 2048 } || (body.trackKey?.length ?: 0) > 2048) {
                call.respond(HttpStatusCode.BadRequest, "Invalid playback state")
                return@post
            }
            val roomId = ColistenRoomManager.createRoom(
                ownerId = userId,
                isOpen = body.isOpen,
                trackId = body.trackId,
                trackKey = body.trackKey,
                queueTrackKeys = body.queueTrackKeys.distinct(),
                positionSeconds = body.positionSeconds,
                playing = body.playing,
                shuffleEnabled = body.shuffleEnabled,
                repeatMode = body.repeatMode,
                controlPauseHostOnly = body.controlPauseHostOnly,
                controlSeekHostOnly = body.controlSeekHostOnly,
                controlShuffleHostOnly = body.controlShuffleHostOnly,
                controlRepeatHostOnly = body.controlRepeatHostOnly,
                controlSkipHostOnly = body.controlSkipHostOnly,
                controlPlaylistHostOnly = body.controlPlaylistHostOnly,
            )
            println(
                "[colisten] REST create_room room=$roomId owner=$userId trackId=${body.trackId} trackKey=${body.trackKey} pos=${body.positionSeconds} playing=${body.playing} shuffle=${body.shuffleEnabled} repeat=${body.repeatMode} queueKeys=${body.queueTrackKeys}",
            )
            call.respond(mapOf("roomId" to roomId))
        }

        get("/colisten/room/{roomId}") {
            val requesterId = call.currentUserId()?.toInt() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@get
            }
            val roomId = call.parameters["roomId"] ?: run {
                call.respond(HttpStatusCode.BadRequest, "Missing roomId")
                return@get
            }
            val state = ColistenRoomManager.snapshot(roomId)
            if (state == null) {
                call.respond(HttpStatusCode.NotFound, "Room not found")
                return@get
            }
            if (!state.isOpen && requesterId != state.ownerId && requesterId !in state.participantIds &&
                !areColistenFriends(requesterId.toLong(), state.ownerId.toLong())) {
                call.respond(HttpStatusCode.Forbidden, "Room is private")
                return@get
            }
            println(
                "[colisten] REST get_room room=$roomId owner=${state.ownerId} v=${state.stateVersion} trackId=${state.trackId} trackKey=${state.trackKey} pos=${state.positionSeconds} playing=${state.playing} shuffle=${state.shuffleEnabled} repeat=${state.repeatMode} participants=${state.participantIds}",
            )
            call.respond(state)
        }

        post("/colisten/room/{roomId}/host-state") {
            val userId = call.currentUserId()?.toInt() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val roomId = call.parameters["roomId"] ?: run {
                call.respond(HttpStatusCode.BadRequest, "Missing roomId")
                return@post
            }
            val body = try { call.receive<ColistenClientMessage>() } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid body")
                return@post
            }
            val result = processColistenPlayback(roomId, userId, body)
            when (result.status) {
                "room_not_found" -> { call.respond(HttpStatusCode.NotFound, "Room not found"); return@post }
                "forbidden" -> { call.respond(HttpStatusCode.Forbidden, "Only the host can publish host state"); return@post }
                "invalid_type", "invalid_payload" -> { call.respond(HttpStatusCode.BadRequest, result.status); return@post }
            }
            if (result.remoteCommand != null) {
                ColistenRoomManager.sendToUser(roomId, result.state!!.ownerId, clientMessageToJson(result.remoteCommand))
            } else if (result.status == "applied" && result.state != null) {
                ColistenRoomManager.broadcast(roomId, stateToJson(result.state))
            }
            // Preserve the mobile REST response shape, including on duplicate or
            // conflicting retries. The WebSocket transport additionally sends ack.
            call.respond(result.state ?: ColistenRoomManager.snapshot(roomId) ?: return@post)
        }

        post("/colisten/room/{roomId}/leave") {
            val userId = call.currentUserId()?.toInt() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val roomId = call.parameters["roomId"] ?: run {
                call.respond(HttpStatusCode.BadRequest, "Missing roomId")
                return@post
            }
            val state = ColistenRoomManager.getState(roomId)
            if (state == null) {
                call.respond(HttpStatusCode.NoContent)
                return@post
            }
            if (state.ownerId == userId) {
                ColistenRoomManager.dismissRoomAsOwner(roomId)
            } else if (userId in state.participantIds) {
                ColistenRoomManager.leaveAndClose(roomId, userId)?.let {
                    ColistenRoomManager.broadcast(roomId, stateToJson(it))
                }
            } else {
                call.respond(HttpStatusCode.Forbidden, "Not a room participant")
                return@post
            }
            call.respond(HttpStatusCode.NoContent)
        }

        get("/colisten/rooms/open") {
            val states = ColistenRoomManager.listOpenRoomStates()
            if (states.isEmpty()) {
                call.respond(emptyList<OpenRoomSummaryRemote>())
                return@get
            }
            val ownerIds = states.map { it.ownerId.toLong() }.distinct()
            val trackIds = states.mapNotNull { it.trackId?.toLong() }.distinct()
            val nickById = newSuspendedTransaction {
                if (ownerIds.isEmpty()) emptyMap()
                else {
                    Users.selectAll().where { Users.id inList ownerIds }
                        .associate { it[Users.id].toInt() to it[Users.nickname] }
                }
            }
            val trackMeta = newSuspendedTransaction {
                if (trackIds.isEmpty()) emptyMap()
                else {
                    Tracks.selectAll().where { Tracks.id inList trackIds }
                        .associate {
                            it[Tracks.id].toInt() to Triple(
                                it[Tracks.title],
                                it[Tracks.artists].artistsDisplay().ifBlank { null },
                                it[Tracks.durationMs]?.div(1000),
                            )
                        }
                }
            }
            val out = states.map { s ->
                val tm = s.trackId?.let { trackMeta[it] }
                OpenRoomSummaryRemote(
                    roomId = s.roomId,
                    ownerId = s.ownerId,
                    ownerNickname = nickById[s.ownerId].orEmpty(),
                    trackId = s.trackId,
                    trackTitle = tm?.first,
                    trackArtist = tm?.second,
                    durationSeconds = tm?.third,
                    positionSeconds = s.positionSeconds,
                    playing = s.playing,
                    listenersCount = s.participantIds.size,
                    stateVersion = s.stateVersion,
                    wallClockMs = s.wallClockMs,
                    serverTimeMs = System.currentTimeMillis(),
                )
            }
            call.respond(out)
        }

        post("/colisten/room/{roomId}/invite") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val roomId = call.parameters["roomId"] ?: run {
                call.respond(HttpStatusCode.BadRequest, "Missing roomId")
                return@post
            }
            val body = try {
                call.receive<ColistenInviteUsersReceive>()
            } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid body")
                return@post
            }
            val state = ColistenRoomManager.getState(roomId) ?: run {
                call.respond(HttpStatusCode.NotFound, "Room not found")
                return@post
            }
            if (state.ownerId.toLong() != uid) {
                call.respond(HttpStatusCode.Forbidden, "Only host can invite")
                return@post
            }
            val targets = body.userIds.map { it.toLong() }
                .filter { it != uid }
                .distinct()
            if (targets.isEmpty()) {
                call.respond(mapOf("invited" to 0))
                return@post
            }
            val existingTargets = newSuspendedTransaction {
                Users.selectAll()
                    .where { Users.id inList targets }
                    .map { it[Users.id] }
                    .distinct()
            }
            existingTargets.forEach { fid ->
                insertNotificationAndPush(
                    recipientId = fid,
                    actorId = uid,
                    type = 20,
                    entityRef = "colisten_room_invite:$roomId",
                    entityId = null,
                )
            }
            call.respond(mapOf("invited" to existingTargets.size))
        }
    }
}
