package com.example.colisten

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Входящее сообщение от клиента (type + опциональные поля). */
@Serializable
data class ColistenClientMessage(
    val type: String,
    val commandId: String? = null,
    val senderSessionId: String? = null,
    val senderSeq: Long? = null,
    val expectedQueueRevision: Long? = null,
    val position: Double? = null,
    val playing: Boolean? = null,
    val trackId: Int? = null,
    val trackKey: String? = null,
    val queueTrackIds: List<Int>? = null,
    val queueTrackKeys: List<String>? = null,
    val shuffleEnabled: Boolean? = null,
    val repeatMode: String? = null,
    val baseStateVersion: Long? = null,
    val explicitAction: Boolean? = null,
    val senderUserId: Int? = null,
    val privateRoom: Boolean? = null,
    val controlPauseHostOnly: Boolean? = null,
    val controlSeekHostOnly: Boolean? = null,
    val controlShuffleHostOnly: Boolean? = null,
    val controlRepeatHostOnly: Boolean? = null,
    val controlSkipHostOnly: Boolean? = null,
    val controlPlaylistHostOnly: Boolean? = null,
    val targetUserId: Int? = null,
    val clientTimeMs: Long? = null,
)

/** Сообщение состояния комнаты от сервера. */
@Serializable
data class ColistenStateMessage(
    val type: String = "state",
    val roomId: String,
    val ownerId: Int,
    val isOpen: Boolean = false,
    val trackId: Int?,
    val trackKey: String? = null,
    val queueTrackIds: List<Int> = emptyList(),
    val queueTrackKeys: List<String> = emptyList(),
    val positionSeconds: Double,
    val playing: Boolean,
    val shuffleEnabled: Boolean = false,
    val repeatMode: String = "off",
    val controlPauseHostOnly: Boolean = true,
    val controlSeekHostOnly: Boolean = true,
    val controlShuffleHostOnly: Boolean = true,
    val controlRepeatHostOnly: Boolean = true,
    val controlSkipHostOnly: Boolean = true,
    val controlPlaylistHostOnly: Boolean = true,
    val participantIds: List<Int>,
    val stateVersion: Long = 0L,
    val wallClockMs: Long = 0L,
    val controlSeq: Long = 0L,
    val queueRevision: Long = 0L,
    val trackEpoch: Long = 0L,
    val hostRecovering: Boolean = false,
    val recoverUntilMs: Long? = null,
    val serverTimeMs: Long = System.currentTimeMillis(),
)

@Serializable
data class ColistenCommandAck(
    val type: String = "command_ack",
    val commandId: String? = null,
    val status: String,
    val stateVersion: Long = 0,
    val state: RoomState? = null,
    val serverTimeMs: Long = System.currentTimeMillis(),
)

fun ackToJson(ack: ColistenCommandAck): String = json.encodeToString(ack)

// The WebSocket protocol is consumed by non-Kotlin clients as well: discriminators
// and false/empty capability values must never disappear as serialization defaults.
private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

@Serializable
data class ColistenPong(
    val type: String = "pong",
    val clientTimeMs: Long? = null,
    val serverTimeMs: Long = System.currentTimeMillis(),
)

fun pongToJson(clientTimeMs: Long?): String = json.encodeToString(ColistenPong(clientTimeMs = clientTimeMs))

fun parseClientMessage(raw: String): ColistenClientMessage? = try {
    json.decodeFromString<ColistenClientMessage>(raw)
} catch (_: Exception) {
    null
}

fun clientMessageToJson(message: ColistenClientMessage): String =
    json.encodeToString(message)

fun stateToJson(state: RoomState): String =
    json.encodeToString(
        ColistenStateMessage(
            roomId = state.roomId,
            ownerId = state.ownerId,
            isOpen = state.isOpen,
            trackId = state.trackId,
            trackKey = state.trackKey,
            queueTrackIds = state.queueTrackIds,
            queueTrackKeys = state.queueTrackKeys,
            positionSeconds = state.positionSeconds,
            playing = state.playing,
            shuffleEnabled = state.shuffleEnabled,
            repeatMode = state.repeatMode,
            controlPauseHostOnly = state.controlPauseHostOnly,
            controlSeekHostOnly = state.controlSeekHostOnly,
            controlShuffleHostOnly = state.controlShuffleHostOnly,
            controlRepeatHostOnly = state.controlRepeatHostOnly,
            controlSkipHostOnly = state.controlSkipHostOnly,
            controlPlaylistHostOnly = state.controlPlaylistHostOnly,
            participantIds = state.participantIds,
            stateVersion = state.stateVersion,
            wallClockMs = state.wallClockMs,
            controlSeq = state.controlSeq,
            queueRevision = state.queueRevision,
            trackEpoch = state.trackEpoch,
            hostRecovering = state.hostRecovering,
            recoverUntilMs = state.recoverUntilMs,
            serverTimeMs = System.currentTimeMillis(),
        ),
    )
