package com.example.colisten

/** Shared, atomic authorization/ordering for REST fallback and WebSocket playback. */
data class ColistenPlaybackResult(
    val status: String,
    val state: RoomState? = null,
    val remoteCommand: ColistenClientMessage? = null,
)

fun processColistenPlayback(
    roomId: String,
    senderUserId: Int,
    message: ColistenClientMessage,
    connectionId: String? = null,
): ColistenPlaybackResult = ColistenRoomManager.serialized {
    val state = ColistenRoomManager.snapshot(roomId)
        ?: return@serialized ColistenPlaybackResult("room_not_found")
    if (connectionId != null && !ColistenRoomManager.isCurrentConnection(roomId, senderUserId, connectionId)) {
        return@serialized ColistenPlaybackResult("stale_connection")
    }
    if (senderUserId != state.ownerId && senderUserId !in state.participantIds) {
        return@serialized ColistenPlaybackResult("forbidden")
    }
    if (message.type !in setOf("host_state", "command")) {
        return@serialized ColistenPlaybackResult("invalid_type", state)
    }
    if (message.type == "host_state" && senderUserId != state.ownerId) {
        return@serialized ColistenPlaybackResult("forbidden", state)
    }
    if ((message.position != null && (!message.position.isFinite() || message.position < 0.0)) ||
        (message.trackId != null && message.trackId <= 0) ||
        (message.queueTrackIds?.size ?: 0) > 1000 || (message.queueTrackKeys?.size ?: 0) > 1000 ||
        (message.trackKey?.length ?: 0) > 2048 ||
        message.queueTrackKeys?.any { it.length > 2048 } == true ||
        (message.senderSessionId?.length ?: 0) > 128 || (message.commandId?.length ?: 0) > 256 ||
        (message.trackId != null && serverTrackId(message.trackKey)?.let { it != message.trackId } == true)
    ) {
        return@serialized ColistenPlaybackResult("invalid_payload", state)
    }
    if (message.expectedQueueRevision != null &&
        (message.queueTrackKeys != null || message.queueTrackIds != null) &&
        message.expectedQueueRevision != state.queueRevision
    ) {
        return@serialized ColistenPlaybackResult("queue_revision_conflict", state)
    }
    // Legacy mobile host snapshots have no ordering fields; keep accepting those.
    val ordering = ColistenRoomManager.acceptCommandOrdering(roomId, senderUserId, message)
    if (ordering != "accepted") return@serialized ColistenPlaybackResult(ordering, state)
    if (message.type == "command" && senderUserId != state.ownerId) {
        val remote = buildRemoteGuestCommand(roomId, message, senderUserId)
        return@serialized ColistenPlaybackResult(if (remote == null) "no_effect" else "forwarded", state, remote)
    }
    if (message.type == "command" && !ColistenRoomManager.shouldAcceptRemoteCommand(roomId, senderUserId, message)) {
        return@serialized ColistenPlaybackResult("duplicate", state)
    }
    val updated = applyHostStateMessage(roomId, message, senderUserId)
    ColistenPlaybackResult("applied", updated?.copy(serverTimeMs = System.currentTimeMillis()))
}

fun updateColistenSettings(
    roomId: String,
    ownerId: Int,
    message: ColistenClientMessage,
    connectionId: String? = null,
): RoomState? = ColistenRoomManager.serialized {
    val state = ColistenRoomManager.getState(roomId) ?: return@serialized null
    if (state.ownerId != ownerId ||
        (connectionId != null && !ColistenRoomManager.isCurrentConnection(roomId, ownerId, connectionId))) {
        return@serialized null
    }
    ColistenRoomManager.updateState(roomId) {
        it.copy(
            isOpen = message.privateRoom?.not() ?: it.isOpen,
            controlPauseHostOnly = message.controlPauseHostOnly ?: it.controlPauseHostOnly,
            controlSeekHostOnly = message.controlSeekHostOnly ?: it.controlSeekHostOnly,
            controlShuffleHostOnly = message.controlShuffleHostOnly ?: it.controlShuffleHostOnly,
            controlRepeatHostOnly = message.controlRepeatHostOnly ?: it.controlRepeatHostOnly,
            controlSkipHostOnly = message.controlSkipHostOnly ?: it.controlSkipHostOnly,
            controlPlaylistHostOnly = message.controlPlaylistHostOnly ?: it.controlPlaylistHostOnly,
        )
    }
}
