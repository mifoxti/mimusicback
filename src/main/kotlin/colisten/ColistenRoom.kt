package com.example.colisten

import kotlinx.serialization.Serializable
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking

internal fun serverTrackId(key: String?): Int? = key?.takeIf { it.startsWith("srv:") }
    ?.removePrefix("srv:")?.toIntOrNull()?.takeIf { it > 0 }

private fun trackIdentity(currentId: Int?, currentKey: String?, requestedId: Int?, requestedKey: String?): Pair<Int?, String?> = when {
    requestedKey != null -> (requestedId ?: serverTrackId(requestedKey)) to requestedKey
    requestedId != null -> requestedId to (if (requestedId == currentId) currentKey ?: "srv:$requestedId" else "srv:$requestedId")
    else -> currentId to currentKey
}

@Serializable
data class RoomState(
    val roomId: String,
    val ownerId: Int,
    val isOpen: Boolean = false,
    val trackId: Int? = null,
    val trackKey: String? = null,
    val queueTrackIds: List<Int> = emptyList(),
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
    val participantIds: List<Int> = emptyList(),
    val stateVersion: Long = 0L,
    val wallClockMs: Long = 0L,
    val controlSeq: Long = 0L,
    val queueRevision: Long = 1L,
    val trackEpoch: Long = 1L,
    val hostRecovering: Boolean = false,
    val recoverUntilMs: Long? = null,
    val serverTimeMs: Long = System.currentTimeMillis(),
)

/** Участник комнаты: userId и функция отправки сообщения в его WebSocket. */
data class RoomParticipant(
    val userId: Int,
    val send: suspend (String) -> Unit,
    val connectionId: String = UUID.randomUUID().toString(),
    val close: suspend () -> Unit = {},
)

/**
 * In-memory хранилище комнат совместного прослушивания.
 */
object ColistenRoomManager {
    private val recoveryExecutor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "colisten-host-recovery").apply { isDaemon = true }
    }
    private val recoveryTasks = ConcurrentHashMap<String, ScheduledFuture<*>>()
    private const val HOST_RECOVERY_MS = 15_000L
    private val lock = ReentrantLock()
    private val rooms = mutableMapOf<String, MutableList<RoomParticipant>>()
    private val roomState = mutableMapOf<String, RoomState>()
    private val userActiveRoom = ConcurrentHashMap<Int, String>()
    private val guestPriorityUntilMs = ConcurrentHashMap<String, Long>()
    private val lastGuestCommandVersion = ConcurrentHashMap<String, Long>()
    private val lastGuestCommandState = ConcurrentHashMap<String, RoomState>()
    private val recentRemoteCommandAtMs = ConcurrentHashMap<String, Long>()
    private val recentCommandIds = ConcurrentHashMap<String, Long>()
    private val lastSenderSeq = ConcurrentHashMap<String, Long>()
    private const val GUEST_PRIORITY_WINDOW_MS = 2200L
    private const val REMOTE_COMMAND_DEDUPE_WINDOW_MS = 900L

    fun getActiveRoomIdForUser(userId: Int): String? = userActiveRoom[userId]

    fun createRoom(
        ownerId: Int,
        isOpen: Boolean,
        trackId: Int?,
        trackKey: String?,
        queueTrackKeys: List<String>,
        positionSeconds: Double,
        playing: Boolean,
        shuffleEnabled: Boolean,
        repeatMode: String,
        controlPauseHostOnly: Boolean,
        controlSeekHostOnly: Boolean,
        controlShuffleHostOnly: Boolean,
        controlRepeatHostOnly: Boolean,
        controlSkipHostOnly: Boolean,
        controlPlaylistHostOnly: Boolean,
    ): String {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        lock.withLock {
            closeRoomsForOwnerLocked(ownerId)
            val (initialTrackId, initialTrackKey) = trackIdentity(null, null, trackId, trackKey)
            roomState[id] = RoomState(
                roomId = id,
                ownerId = ownerId,
                isOpen = isOpen,
                trackId = initialTrackId,
                trackKey = initialTrackKey,
                queueTrackIds = if (queueTrackKeys.isNotEmpty()) queueTrackKeys.mapNotNull(::serverTrackId) else initialTrackId?.let { listOf(it) } ?: emptyList(),
                queueTrackKeys = if (queueTrackKeys.isNotEmpty()) queueTrackKeys else initialTrackKey?.let { listOf(it) } ?: emptyList(),
                positionSeconds = positionSeconds.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
                playing = playing,
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode.trim().lowercase().takeIf { it in setOf("off", "all", "one") } ?: "off",
                controlPauseHostOnly = controlPauseHostOnly,
                controlSeekHostOnly = controlSeekHostOnly,
                controlShuffleHostOnly = controlShuffleHostOnly,
                controlRepeatHostOnly = controlRepeatHostOnly,
                controlSkipHostOnly = controlSkipHostOnly,
                controlPlaylistHostOnly = controlPlaylistHostOnly,
                participantIds = listOf(ownerId),
                stateVersion = 1L,
                wallClockMs = now,
            )
            rooms[id] = mutableListOf()
            userActiveRoom[ownerId] = id
            // A successful REST create followed by a failed WebSocket handshake
            // must not leave an immortal, publicly listed room behind.
            recoveryTasks[id] = recoveryExecutor.schedule({
                runBlocking {
                    val participants = lock.withLock {
                        if (roomState[id] == null || rooms[id]?.any { it.userId == ownerId } == true) return@runBlocking
                        val snapshot = rooms[id]?.toList().orEmpty()
                        removeRoomLocked(id)
                        snapshot
                    }
                    notifyAndClose(participants, "room_closed", id)
                }
            }, HOST_RECOVERY_MS, TimeUnit.MILLISECONDS)
        }
        return id
    }

    fun getState(roomId: String): RoomState? = lock.withLock { roomState[roomId] }

    /** Fresh time-of-response, while positionSeconds remains anchored at wallClockMs. */
    fun snapshot(roomId: String): RoomState? = lock.withLock {
        roomState[roomId]?.copy(serverTimeMs = System.currentTimeMillis())
    }

    fun <T> serialized(block: () -> T): T = lock.withLock(block)

    fun isCurrentConnection(roomId: String, userId: Int, connectionId: String): Boolean = lock.withLock {
        rooms[roomId]?.any { it.userId == userId && it.connectionId == connectionId } == true
    }

    fun listOpenRoomStates(): List<RoomState> = lock.withLock {
        roomState.values
            .filter { it.isOpen }
            .groupBy { it.ownerId }
            .map { (_, rooms) ->
                rooms.maxWith(
                    compareBy<RoomState> { it.participantIds.size }
                        .thenBy { it.wallClockMs },
                )!!
            }
            .sortedWith(
                compareByDescending<RoomState> { it.participantIds.size }
                    .thenByDescending { it.wallClockMs },
            )
    }

    private fun closeRoomsForOwnerLocked(ownerId: Int, exceptRoomId: String? = null) {
        val staleIds = roomState.filterValues { state ->
            state.ownerId == ownerId && state.roomId != exceptRoomId
        }.keys.toList()
        for (roomId in staleIds) {
            val participants = rooms[roomId]?.toList().orEmpty()
            removeRoomLocked(roomId)
            recoveryExecutor.execute { runBlocking { notifyAndClose(participants, "room_closed", roomId) } }
        }
    }

    private fun removeRoomLocked(roomId: String) {
        rooms.remove(roomId)
        roomState.remove(roomId)
        guestPriorityUntilMs.remove(roomId)
        lastGuestCommandVersion.remove(roomId)
        lastGuestCommandState.remove(roomId)
        recentRemoteCommandAtMs.keys.removeIf { key -> key.startsWith("$roomId|") }
        recentCommandIds.keys.removeIf { key -> key.startsWith("$roomId|") }
        recoveryTasks.remove(roomId)?.cancel(false)
        lastSenderSeq.keys.removeIf { it.startsWith("$roomId|") }
        userActiveRoom.filterValues { it == roomId }.keys.forEach { userActiveRoom.remove(it) }
    }

    /** Атомарно обновить состояние; изменения настроек сохраняют временную точку воспроизведения. */
    fun updateState(roomId: String, resetPlaybackAnchor: Boolean = false, transform: (RoomState) -> RoomState): RoomState? {
        lock.withLock {
            val cur = roomState[roomId] ?: return null
            val transformed = transform(cur)
            if (transformed === cur || (transformed == cur && !resetPlaybackAnchor)) {
                return cur
            }
            val now = System.currentTimeMillis()
            val sameTrack = transformed.trackId == cur.trackId && transformed.trackKey == cur.trackKey
            val preservePosition = !resetPlaybackAnchor && sameTrack && transformed.positionSeconds == cur.positionSeconds
            val preserveAnchor = preservePosition && transformed.playing == cur.playing
            val next = transformed.copy(
                positionSeconds = if (preservePosition && !preserveAnchor) advancePlaybackAnchorIfNeeded(cur, now).first else transformed.positionSeconds,
                stateVersion = cur.stateVersion + 1,
                wallClockMs = if (preserveAnchor) cur.wallClockMs else now,
                queueRevision = cur.queueRevision + if (transformed.queueTrackIds != cur.queueTrackIds || transformed.queueTrackKeys != cur.queueTrackKeys) 1 else 0,
                trackEpoch = cur.trackEpoch + if (!sameTrack) 1 else 0,
                serverTimeMs = now,
            )
            roomState[roomId] = next
            return next
        }
    }

    fun setState(roomId: String, state: RoomState) {
        lock.withLock {
            roomState[roomId] = state
        }
    }

    /**
     * Для служебных апдейтов (join/leave) нельзя "обнулять" тайминг комнаты.
     * Если комната играет, продвигаем позицию на прошедшее время и только потом
     * переносим wallClock к now.
     */
    private fun advancePlaybackAnchorIfNeeded(state: RoomState, now: Long): Pair<Double, Long> {
        if (!state.playing) return state.positionSeconds to state.wallClockMs
        val wallClock = state.wallClockMs
        if (wallClock <= 0L) return state.positionSeconds to now
        val elapsedMs = (now - wallClock).coerceAtLeast(0L)
        val nextPosition = state.positionSeconds + (elapsedMs / 1000.0)
        return nextPosition to now
    }

    fun joinRoom(
        roomId: String,
        userId: Int,
        connectionId: String = UUID.randomUUID().toString(),
        close: suspend () -> Unit = {},
        send: suspend (String) -> Unit,
    ): RoomState? {
        lock.withLock {
            val state = roomState[roomId] ?: return null
            val previousRoomId = userActiveRoom[userId]?.takeIf { it != roomId }
            if (previousRoomId != null) {
                val previous = rooms[previousRoomId]?.filter { it.userId == userId }.orEmpty()
                if (roomState[previousRoomId]?.ownerId == userId) {
                    val all = rooms[previousRoomId]?.toList().orEmpty()
                    removeRoomLocked(previousRoomId)
                    recoveryExecutor.execute { runBlocking { notifyAndClose(all, "room_closed", previousRoomId) } }
                } else {
                    leaveRoom(previousRoomId, userId)
                    recoveryExecutor.execute { runBlocking {
                        notifyAndClose(previous, "replaced", previousRoomId)
                        snapshot(previousRoomId)?.let { broadcast(previousRoomId, stateToJson(it)) }
                    } }
                }
            }
            val list = rooms.getOrPut(roomId) { mutableListOf() }
            val replaced = list.filter { it.userId == userId }
            list.removeAll { it.userId == userId }
            list.add(RoomParticipant(userId, send, connectionId, close))
            if (replaced.isNotEmpty()) {
                recoveryExecutor.execute { runBlocking { notifyAndClose(replaced, "replaced", roomId) } }
            }
            val ids = (listOf(state.ownerId) + list.map { it.userId }).distinct()
            val now = System.currentTimeMillis()
            val (positionSeconds, wallClockMs) = advancePlaybackAnchorIfNeeded(state, now)
            val next = state.copy(
                participantIds = ids,
                positionSeconds = positionSeconds,
                stateVersion = state.stateVersion + 1,
                wallClockMs = wallClockMs,
                hostRecovering = if (userId == state.ownerId) false else state.hostRecovering,
                recoverUntilMs = if (userId == state.ownerId) null else state.recoverUntilMs,
                serverTimeMs = now,
            )
            roomState[roomId] = next
            if (userId == state.ownerId) recoveryTasks.remove(roomId)?.cancel(false)
            userActiveRoom[userId] = roomId
            return next
        }
    }

    /** Immutable administrative snapshot; does not expose WebSocket callbacks. */
    fun listRoomStates(): List<RoomState> = lock.withLock {
        roomState.values.sortedByDescending { it.wallClockMs }.toList()
    }

    /** Temporary owner disconnect: preserve the room for reconnect, then close after 15s. */
    fun markOwnerDisconnected(roomId: String, userId: Int, connectionId: String): RoomState? {
        lock.withLock {
            val state = roomState[roomId] ?: return null
            if (state.ownerId != userId || rooms[roomId]?.none { it.userId == userId && it.connectionId == connectionId } != false) return null
            rooms[roomId]?.removeAll { it.userId == userId && it.connectionId == connectionId }
            val now = System.currentTimeMillis()
            val next = state.copy(hostRecovering = true, recoverUntilMs = now + HOST_RECOVERY_MS, serverTimeMs = now, stateVersion = state.stateVersion + 1)
            roomState[roomId] = next
            recoveryTasks.remove(roomId)?.cancel(false)
            recoveryTasks[roomId] = recoveryExecutor.schedule({
                runBlocking { expireOwnerRecovery(roomId) }
            }, HOST_RECOVERY_MS, TimeUnit.MILLISECONDS)
            return next
        }
    }

    internal suspend fun expireOwnerRecovery(roomId: String, nowMs: Long = System.currentTimeMillis()) {
        val participants = lock.withLock {
            val current = roomState[roomId] ?: return
            if (!current.hostRecovering || (current.recoverUntilMs ?: Long.MAX_VALUE) > nowMs) return
            val snapshot = rooms[roomId]?.toList().orEmpty()
            removeRoomLocked(roomId)
            snapshot
        }
        notifyAndClose(participants, "room_closed", roomId)
    }

    private suspend fun notifyAndClose(participants: List<RoomParticipant>, type: String, roomId: String) = coroutineScope {
        participants.map { participant -> async {
            try { withTimeoutOrNull(350) { participant.send("""{"type":"$type","roomId":"$roomId"}""") } } catch (_: Exception) { }
            try { withTimeoutOrNull(350) { participant.close() } } catch (_: Exception) { }
        } }.awaitAll()
        Unit
    }

    suspend fun kickParticipant(roomId: String, ownerId: Int, targetUserId: Int, connectionId: String? = null): RoomState? {
        val removed = lock.withLock {
            val current = roomState[roomId] ?: return null
            if (current.ownerId != ownerId || targetUserId == ownerId) return null
            if (connectionId != null && !isCurrentConnection(roomId, ownerId, connectionId)) return null
            val participants = rooms[roomId]?.filter { it.userId == targetUserId }.orEmpty()
            if (participants.isEmpty()) return current
            leaveRoom(roomId, targetUserId)
            participants
        }
        notifyAndClose(removed, "kicked", roomId)
        return snapshot(roomId)
    }

    suspend fun leaveAndClose(roomId: String, userId: Int): RoomState? {
        val removed = lock.withLock {
            val participants = rooms[roomId]?.filter { it.userId == userId }.orEmpty()
            leaveRoom(roomId, userId)
            participants
        }
        notifyAndClose(removed, "room_left", roomId)
        return snapshot(roomId)
    }

    fun acceptCommandOrdering(roomId: String, senderUserId: Int, msg: ColistenClientMessage): String = lock.withLock {
        val session = msg.senderSessionId?.trim().orEmpty()
        val seq = msg.senderSeq
        // Older clients have neither field; preserve their transport support.
        if (session.isBlank() && seq == null) return "accepted"
        if (session.isBlank() || seq == null || seq < 0L) return "missing_ordering"
        val key = "$roomId|$senderUserId|$session"
        val previous = lastSenderSeq[key]
        if (previous != null && seq <= previous) return if (seq == previous) "duplicate" else "out_of_order"
        lastSenderSeq[key] = seq
        "accepted"
    }

    /** Хост завершил комнату: уведомить гостей и удалить комнату с сервера. */
    suspend fun dismissRoomAsOwner(roomId: String, connectionId: String? = null) {
        val participants = lock.withLock {
            val st = roomState[roomId] ?: return
            if (connectionId != null && rooms[roomId]?.none { it.userId == st.ownerId && it.connectionId == connectionId } != false) return
            val snapshot = rooms[roomId]?.toList() ?: emptyList()
            removeRoomLocked(roomId)
            snapshot
        }
        notifyAndClose(participants, "room_closed", roomId)
        println("[colisten] room dismissed by owner room=$roomId participants=${participants.size}")
    }

    fun leaveRoom(roomId: String, userId: Int, connectionId: String? = null): RoomState? {
        var out: RoomState? = null
        lock.withLock {
            if (connectionId != null && rooms[roomId]?.none { it.userId == userId && it.connectionId == connectionId } != false) return null
            rooms[roomId]?.removeAll { it.userId == userId }
            val list = rooms[roomId]
            if (list == null) {
                if (userActiveRoom[userId] == roomId) userActiveRoom.remove(userId)
                return null
            }
            val st = roomState[roomId]
            if (st != null) {
                val ids = (listOf(st.ownerId) + list.map { it.userId }).distinct()
                val now = System.currentTimeMillis()
                val (positionSeconds, wallClockMs) = advancePlaybackAnchorIfNeeded(st, now)
                val next = st.copy(
                    participantIds = ids,
                    positionSeconds = positionSeconds,
                    stateVersion = st.stateVersion + 1,
                    wallClockMs = wallClockMs,
                )
                roomState[roomId] = next
                out = next
            }
            if (list.isEmpty() && userId == st?.ownerId) {
                removeRoomLocked(roomId)
                out = null
            }
            if (userActiveRoom[userId] == roomId) userActiveRoom.remove(userId)
        }
        return out
    }

    suspend fun broadcast(roomId: String, message: String) {
        val list = lock.withLock { rooms[roomId]?.toList() ?: emptyList() }
        val results = coroutineScope { list.map { p -> async {
            try { withTimeoutOrNull(350) { p.send(message); true } == true } catch (_: Exception) { false }
        } }.awaitAll() }
        val failedParticipants = list.zip(results).filter { !it.second }.map { it.first }
        failedParticipants.forEach { println("[colisten] broadcast failed room=$roomId user=${it.userId}; pruning participant") }
        for (participant in failedParticipants) {
            if (getState(roomId)?.ownerId != participant.userId) leaveRoom(roomId, participant.userId, participant.connectionId)
            // Closing also wakes the owner's handler and starts host recovery.
            try { withTimeoutOrNull(350) { participant.close() } } catch (_: Exception) { }
        }
        if (failedParticipants.any { it.userId != getState(roomId)?.ownerId }) {
            snapshot(roomId)?.let { broadcast(roomId, stateToJson(it)) }
        }
    }

    fun getParticipants(roomId: String): List<RoomParticipant> =
        lock.withLock { rooms[roomId]?.toList() ?: emptyList() }

    suspend fun sendToUser(roomId: String, userId: Int, message: String): Boolean {
        val participant = lock.withLock {
            rooms[roomId]?.firstOrNull { it.userId == userId }
        } ?: return false
        return try {
            withTimeoutOrNull(350) {
                participant.send(message)
                true
            } == true
        } catch (_: Exception) {
            false
        }
    }

    fun markGuestPriorityWindow(roomId: String) {
        guestPriorityUntilMs[roomId] = System.currentTimeMillis() + GUEST_PRIORITY_WINDOW_MS
    }

    fun isGuestPriorityWindowActive(roomId: String): Boolean =
        (guestPriorityUntilMs[roomId] ?: 0L) > System.currentTimeMillis()

    fun markGuestCommandVersion(roomId: String, stateVersion: Long) {
        if (stateVersion > 0L) {
            lastGuestCommandVersion[roomId] = stateVersion
        }
    }

    fun markGuestCommandState(roomId: String, state: RoomState) {
        lastGuestCommandState[roomId] = state
        markGuestCommandVersion(roomId, state.stateVersion)
    }

    fun clearGuestCommandState(roomId: String) {
        lastGuestCommandVersion.remove(roomId)
        lastGuestCommandState.remove(roomId)
    }

    fun isStaleAgainstGuestCommand(roomId: String, baseStateVersion: Long): Boolean {
        val guestVersion = lastGuestCommandVersion[roomId] ?: return false
        return baseStateVersion < guestVersion
    }

    fun conflictsWithLastGuestCommand(roomId: String, msg: ColistenClientMessage): Boolean {
        val guest = lastGuestCommandState[roomId] ?: return false
        val requestedTrackKey = msg.trackKey ?: guest.trackKey
        val requestedTrackId = msg.trackId ?: guest.trackId
        val requestedPlaying = msg.playing ?: guest.playing
        val requestedShuffle = msg.shuffleEnabled ?: guest.shuffleEnabled
        val requestedRepeat = msg.repeatMode
            ?.trim()
            ?.lowercase()
            ?.takeIf { mode -> mode == "off" || mode == "all" || mode == "one" }
            ?: guest.repeatMode

        return requestedTrackId != guest.trackId ||
            requestedTrackKey != guest.trackKey ||
            requestedPlaying != guest.playing ||
            requestedShuffle != guest.shuffleEnabled ||
            requestedRepeat != guest.repeatMode
    }

    fun shouldAcceptRemoteCommand(roomId: String, senderUserId: Int, command: ColistenClientMessage): Boolean = lock.withLock {
        val commandId = command.commandId?.trim().orEmpty()
        val now = System.currentTimeMillis()
        if (commandId.isNotEmpty()) {
            val identity = "$roomId|$senderUserId|${command.senderSessionId.orEmpty()}|$commandId"
            if (recentCommandIds[identity]?.let { now - it <= 30_000L } == true) return false
            recentCommandIds[identity] = now
            recentCommandIds.entries.removeIf { now - it.value > 60_000L }
            // Distinct explicit commands may have identical payloads (e.g. seek to
            // zero twice). Only legacy commands need payload-based deduplication.
            return true
        }
        val positionBucket = command.position
            ?.let { pos -> (pos * 2).toLong() } // 500ms buckets absorb WS/REST serialization noise.
            ?: -1L
        val key = listOf(
            roomId,
            senderUserId,
            command.playing,
            positionBucket,
            command.trackId,
            command.trackKey,
            command.shuffleEnabled,
            command.repeatMode,
            command.queueTrackIds?.joinToString(","),
            command.queueTrackKeys?.joinToString(","),
        ).joinToString("|")
        val previous = recentRemoteCommandAtMs[key]
        if (previous != null && now - previous <= REMOTE_COMMAND_DEDUPE_WINDOW_MS) {
            println("[colisten] remote_command duplicate suppressed room=$roomId sender=$senderUserId")
            return false
        }
        recentRemoteCommandAtMs[key] = now
        recentRemoteCommandAtMs.entries.removeIf { now - it.value > 10_000L }
        return true
    }
}

fun applyHostStateMessage(roomId: String, msg: ColistenClientMessage, senderUserId: Int? = null): RoomState? =
    ColistenRoomManager.updateState(roomId, resetPlaybackAnchor = msg.position != null &&
        (senderUserId == null || senderUserId == ColistenRoomManager.getState(roomId)?.ownerId)) { cur ->
        val senderIsOwner = senderUserId == null || senderUserId == cur.ownerId
        val explicitAction = msg.explicitAction == true
        if (senderIsOwner &&
            msg.type != "command" &&
            !explicitAction &&
            ColistenRoomManager.isGuestPriorityWindowActive(roomId)
        ) {
            println(
                "[colisten] owner host_state suppressed room=$roomId sender=$senderUserId " +
                    "reason=guest_priority_window",
            )
            return@updateState cur
        }
        if (senderIsOwner &&
            msg.type != "command" &&
            !explicitAction &&
            msg.baseStateVersion != null &&
            msg.baseStateVersion > 0L &&
            ColistenRoomManager.isStaleAgainstGuestCommand(roomId, msg.baseStateVersion)
        ) {
            println(
                "[colisten] owner host_state suppressed room=$roomId sender=$senderUserId " +
                    "reason=stale_guest_base base=${msg.baseStateVersion} current=${cur.stateVersion}",
            )
            return@updateState cur
        }
        if (senderIsOwner &&
            msg.type != "command" &&
            !explicitAction &&
            ColistenRoomManager.conflictsWithLastGuestCommand(roomId, msg)
        ) {
            println(
                "[colisten] owner host_state suppressed room=$roomId sender=$senderUserId " +
                    "reason=guest_conflict",
            )
            return@updateState cur
        }
        val canPause = senderIsOwner || !cur.controlPauseHostOnly
        val canSeek = senderIsOwner || !cur.controlSeekHostOnly
        val canShuffle = senderIsOwner || !cur.controlShuffleHostOnly
        val canRepeat = senderIsOwner || !cur.controlRepeatHostOnly
        val canSkip = senderIsOwner || !cur.controlSkipHostOnly
        val canEditPlaylist = senderIsOwner || !cur.controlPlaylistHostOnly
        if (msg.expectedQueueRevision != null &&
            (msg.queueTrackIds != null || msg.queueTrackKeys != null) &&
            msg.expectedQueueRevision != cur.queueRevision
        ) {
            println("[colisten] queue revision conflict room=$roomId expected=${msg.expectedQueueRevision} actual=${cur.queueRevision}")
            return@updateState cur
        }
        val requestedQueueIds = msg.queueTrackIds
            ?.filter { id -> id > 0 }
            ?.distinct()
        val requestedQueueKeys = msg.queueTrackKeys
            ?.map { key -> key.trim() }
            ?.filter { key -> key.isNotEmpty() }
            ?.distinct()
        val normalized = if (canEditPlaylist) requestedQueueIds ?: requestedQueueKeys?.mapNotNull(::serverTrackId) ?: cur.queueTrackIds else cur.queueTrackIds
        val normalizedKeys = if (canEditPlaylist) requestedQueueKeys ?: requestedQueueIds?.map { "srv:$it" } ?: cur.queueTrackKeys else cur.queueTrackKeys
        val (nextTrackId, nextTrackKey) = if (canSkip) {
            trackIdentity(cur.trackId, cur.trackKey, msg.trackId, msg.trackKey)
        } else cur.trackId to cur.trackKey
        val nextRepeatMode = msg.repeatMode
            ?.trim()
            ?.lowercase()
            ?.takeIf { mode -> mode == "off" || mode == "all" || mode == "one" }
            ?.takeIf { canRepeat }
            ?: cur.repeatMode
        val trackChanged = nextTrackId != cur.trackId || nextTrackKey != cur.trackKey
        val next = cur.copy(
            trackId = nextTrackId,
            trackKey = nextTrackKey,
            queueTrackIds = normalized,
            queueTrackKeys = normalizedKeys,
            positionSeconds = if (canSeek || trackChanged) msg.position ?: cur.positionSeconds else cur.positionSeconds,
            playing = if (canPause || trackChanged) msg.playing ?: cur.playing else cur.playing,
            shuffleEnabled = if (canShuffle) msg.shuffleEnabled ?: cur.shuffleEnabled else cur.shuffleEnabled,
            repeatMode = nextRepeatMode,
            // Инкрементируем controlSeq для каждой явной команды, чтобы гости
            // не отфильтровывали сообщение по staleVersion даже при неизменном state.
            controlSeq = if (explicitAction) cur.controlSeq + 1 else cur.controlSeq,
        )
        println(
            "[colisten] apply_state room=$roomId sender=$senderUserId owner=${cur.ownerId} type=${msg.type} " +
                "canPause=$canPause canSeek=$canSeek canShuffle=$canShuffle canRepeat=$canRepeat canSkip=$canSkip canQueue=$canEditPlaylist " +
                "req(trackId=${msg.trackId},key=${msg.trackKey},pos=${msg.position},playing=${msg.playing},shuffle=${msg.shuffleEnabled},repeat=${msg.repeatMode},queueKeys=${msg.queueTrackKeys?.size ?: -1}) " +
                "next(trackId=${next.trackId},key=${next.trackKey},pos=${next.positionSeconds},playing=${next.playing},shuffle=${next.shuffleEnabled},repeat=${next.repeatMode},queueKeys=${next.queueTrackKeys.size})",
        )
        if (senderIsOwner && msg.type != "command" && explicitAction) {
            ColistenRoomManager.clearGuestCommandState(roomId)
        }
        next
    }

fun applyGuestCommandMessage(roomId: String, msg: ColistenClientMessage, senderUserId: Int): RoomState? {
    val current = ColistenRoomManager.getState(roomId) ?: return null
    if (senderUserId == current.ownerId) return current
    val updated = applyHostStateMessage(roomId, msg, senderUserId)
    if (updated != null) {
        ColistenRoomManager.markGuestPriorityWindow(roomId)
        ColistenRoomManager.markGuestCommandState(roomId, updated)
    }
    return updated
}

fun buildRemoteGuestCommand(roomId: String, msg: ColistenClientMessage, senderUserId: Int): ColistenClientMessage? {
    val cur = ColistenRoomManager.getState(roomId) ?: return null
    if (senderUserId == cur.ownerId) return null
    if (senderUserId !in cur.participantIds) return null

    val canPause = !cur.controlPauseHostOnly
    val canSeek = !cur.controlSeekHostOnly
    val canShuffle = !cur.controlShuffleHostOnly
    val canRepeat = !cur.controlRepeatHostOnly
    val canSkip = !cur.controlSkipHostOnly
    val canEditPlaylist = !cur.controlPlaylistHostOnly
    val requestedQueueIds = msg.queueTrackIds
        ?.filter { id -> id > 0 }
        ?.distinct()
    val requestedQueueKeys = msg.queueTrackKeys
        ?.map { key -> key.trim() }
        ?.filter { key -> key.isNotEmpty() }
        ?.distinct()
    val requestedTrackId = msg.trackId?.takeIf { id -> id > 0 }
    val requestedTrackKey = msg.trackKey
        ?.trim()
        ?.takeIf { key -> key.isNotEmpty() }
    val normalizedRepeat = msg.repeatMode
        ?.trim()
        ?.lowercase()
        ?.takeIf { mode -> mode == "off" || mode == "all" || mode == "one" }
    val hasTrackChange = canSkip &&
        ((requestedTrackId != null && requestedTrackId != cur.trackId) ||
            (requestedTrackKey != null && requestedTrackKey != cur.trackKey))
    if (hasTrackChange && !canEditPlaylist) {
        val targetId = requestedTrackId ?: serverTrackId(requestedTrackKey)
        val targetKey = requestedTrackKey ?: targetId?.let { "srv:$it" }
        if ((targetId == null || targetId !in cur.queueTrackIds) &&
            (targetKey == null || targetKey !in cur.queueTrackKeys)) return null
    }
    val command = ColistenClientMessage(
        type = "remote_command",
        commandId = msg.commandId,
        senderSessionId = msg.senderSessionId,
        senderSeq = msg.senderSeq,
        expectedQueueRevision = msg.expectedQueueRevision,
        position = if (canSeek || hasTrackChange) msg.position else null,
        playing = if (canPause || hasTrackChange) msg.playing else null,
        trackId = if (hasTrackChange) requestedTrackId else null,
        trackKey = if (hasTrackChange) requestedTrackKey else null,
        queueTrackIds = if (canEditPlaylist) requestedQueueIds else null,
        queueTrackKeys = if (canEditPlaylist) requestedQueueKeys else null,
        shuffleEnabled = if (canShuffle) msg.shuffleEnabled else null,
        repeatMode = if (canRepeat) normalizedRepeat else null,
        senderUserId = senderUserId,
    )
    val hasAnyEffect = command.position != null ||
        command.playing != null ||
        command.trackId != null ||
        command.trackKey != null ||
        command.queueTrackIds != null ||
        command.queueTrackKeys != null ||
        command.shuffleEnabled != null ||
        command.repeatMode != null
    if (!hasAnyEffect) return null
    if (!ColistenRoomManager.shouldAcceptRemoteCommand(roomId, senderUserId, command)) {
        return null
    }
    println(
        "[colisten] remote_command built room=$roomId sender=$senderUserId owner=${cur.ownerId} " +
            "canPause=$canPause canSeek=$canSeek canShuffle=$canShuffle canRepeat=$canRepeat canSkip=$canSkip canQueue=$canEditPlaylist " +
            "cmd(trackId=${command.trackId},key=${command.trackKey},pos=${command.position},playing=${command.playing},shuffle=${command.shuffleEnabled},repeat=${command.repeatMode},queueKeys=${command.queueTrackKeys?.size ?: -1})",
    )
    return command
}
