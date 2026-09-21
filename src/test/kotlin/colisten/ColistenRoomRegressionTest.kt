package com.example.colisten

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ColistenRoomRegressionTest {
    @Test fun orderingRejectsLateFallbackAndAcceptsNewSession() = runTest {
        val id = room()
        try {
            fun command(seq: Long, session: String = "phone") = ColistenClientMessage(
                type = "command", commandId = "$session:$seq",
                senderSessionId = session, senderSeq = seq,
            )
            assertEquals("accepted", ColistenRoomManager.acceptCommandOrdering(id, 91001, command(1)))
            assertEquals("accepted", ColistenRoomManager.acceptCommandOrdering(id, 91001, command(3)))
            assertEquals("out_of_order", ColistenRoomManager.acceptCommandOrdering(id, 91001, command(2)))
            assertEquals("duplicate", ColistenRoomManager.acceptCommandOrdering(id, 91001, command(3)))
            assertEquals("accepted", ColistenRoomManager.acceptCommandOrdering(id, 91001, command(1, "reopened")))
            assertEquals("accepted", ColistenRoomManager.acceptCommandOrdering(id, 91001, ColistenClientMessage(type = "command")))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    private fun room(): String = ColistenRoomManager.createRoom(
        ownerId = 91001, isOpen = true, trackId = 2, trackKey = "srv:2",
        queueTrackKeys = listOf("srv:1", "srv:2"), positionSeconds = 10.0,
        playing = true, shuffleEnabled = false, repeatMode = "off",
        controlPauseHostOnly = true, controlSeekHostOnly = true,
        controlShuffleHostOnly = true, controlRepeatHostOnly = true,
        controlSkipHostOnly = true, controlPlaylistHostOnly = true,
    )

    @Test fun partialUpdatePreservesCurrentTrack() = runTest {
        val id = room()
        try {
            val before = ColistenRoomManager.getState(id)!!
            ColistenRoomManager.setState(id, before.copy(queueTrackIds = listOf(1, 2)))
            val after = applyHostStateMessage(id, ColistenClientMessage(type = "host_state", playing = false))!!
            assertEquals(2, after.trackId)
            assertEquals("srv:2", after.trackKey)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun settingsPreservePlaybackAnchor() = runTest {
        val id = room()
        try {
            val before = ColistenRoomManager.getState(id)!!.copy(wallClockMs = System.currentTimeMillis() - 5000)
            ColistenRoomManager.setState(id, before)
            val after = ColistenRoomManager.updateState(id) { it.copy(controlSeekHostOnly = false) }!!
            assertEquals(before.wallClockMs, after.wallClockMs)
            assertEquals(before.positionSeconds, after.positionSeconds)
            assertEquals(before.stateVersion + 1, after.stateVersion)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun pauseWithoutPositionCapturesElapsedPlayback() = runTest {
        val id = room()
        try {
            ColistenRoomManager.setState(id, ColistenRoomManager.getState(id)!!.copy(wallClockMs = System.currentTimeMillis() - 5000))
            val after = applyHostStateMessage(id, ColistenClientMessage(type = "host_state", playing = false))!!
            assertTrue(after.positionSeconds >= 15.0)
            assertFalse(after.playing)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun explicitPositionResetsAnchorEvenWhenPositionIsUnchanged() = runTest {
        val id = room()
        try {
            val oldAnchor = System.currentTimeMillis() - 5000
            ColistenRoomManager.setState(id, ColistenRoomManager.getState(id)!!.copy(wallClockMs = oldAnchor))
            val after = applyHostStateMessage(id, ColistenClientMessage(type = "host_state", position = 10.0))!!
            assertEquals(10.0, after.positionSeconds)
            assertTrue(after.wallClockMs > oldAnchor)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun staleGuestCleanupKeepsReplacementConnection() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 91002, "old") {}
            ColistenRoomManager.joinRoom(id, 91002, "new") {}
            assertNull(ColistenRoomManager.leaveRoom(id, 91002, "old"))
            assertEquals(id, ColistenRoomManager.getActiveRoomIdForUser(91002))
            assertEquals("new", ColistenRoomManager.getParticipants(id).single().connectionId)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun staleOwnerCleanupKeepsRoom() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 91001, "old") {}
            ColistenRoomManager.joinRoom(id, 91001, "new") {}
            ColistenRoomManager.dismissRoomAsOwner(id, "old")
            assertNotNull(ColistenRoomManager.getState(id))
            assertEquals(id, ColistenRoomManager.getActiveRoomIdForUser(91001))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun failedGuestSendCleansPresence() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 91002) { error("disconnected") }
            ColistenRoomManager.broadcast(id, "test")
            assertEquals(listOf(91001), ColistenRoomManager.getState(id)!!.participantIds)
            assertNull(ColistenRoomManager.getActiveRoomIdForUser(91002))
            assertTrue(ColistenRoomManager.getParticipants(id).isEmpty())
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun failedOldSendDoesNotPruneReplacement() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 91002, "old") {
                ColistenRoomManager.joinRoom(id, 91002, "new") {}
                error("old disconnected")
            }
            ColistenRoomManager.broadcast(id, "test")
            assertEquals("new", ColistenRoomManager.getParticipants(id).single().connectionId)
            assertEquals(id, ColistenRoomManager.getActiveRoomIdForUser(91002))
            assertTrue(91002 in ColistenRoomManager.getState(id)!!.participantIds)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }
}
