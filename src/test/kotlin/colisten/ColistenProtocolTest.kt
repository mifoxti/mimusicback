package com.example.colisten

import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ColistenProtocolTest {
    private fun room(): String = ColistenRoomManager.createRoom(
        ownerId = 92001, isOpen = true, trackId = 1, trackKey = "srv:1",
        queueTrackKeys = listOf("srv:1", "srv:2"), positionSeconds = 10.0,
        playing = true, shuffleEnabled = false, repeatMode = "off",
        controlPauseHostOnly = false, controlSeekHostOnly = true,
        controlShuffleHostOnly = true, controlRepeatHostOnly = true,
        controlSkipHostOnly = true, controlPlaylistHostOnly = true,
    )

    @Test fun oldOwnerConnectionCannotPublishAfterReplacement() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 92001, "old") {}
            ColistenRoomManager.joinRoom(id, 92001, "new") {}
            val result = processColistenPlayback(id, 92001, ColistenClientMessage(type = "host_state", playing = false), "old")
            assertEquals("stale_connection", result.status)
            assertTrue(ColistenRoomManager.getState(id)!!.playing)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun kickedGuestLosesAuthorizationAndConnection() = runTest {
        val id = room()
        try {
            var closed = false
            val events = mutableListOf<String>()
            ColistenRoomManager.joinRoom(id, 92002, "guest", close = { closed = true }) { events += it }
            ColistenRoomManager.kickParticipant(id, 92001, 92002)
            assertTrue(closed)
            assertTrue(events.single().contains("\"type\":\"kicked\""))
            assertEquals("stale_connection", processColistenPlayback(id, 92002, ColistenClientMessage(type = "command", playing = false), "guest").status)
            assertEquals("forbidden", processColistenPlayback(id, 92002, ColistenClientMessage(type = "host_state", playing = false)).status)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun recoveryExpiryNotifiesAndClosesGuestsButReconnectCancelsIt() = runTest {
        val id = room()
        try {
            val events = mutableListOf<String>()
            var closed = false
            ColistenRoomManager.joinRoom(id, 92001, "owner") {}
            ColistenRoomManager.joinRoom(id, 92002, "guest", close = { closed = true }) { events += it }
            val recovering = ColistenRoomManager.markOwnerDisconnected(id, 92001, "owner")!!
            assertFalse(ColistenRoomManager.isCurrentConnection(id, 92001, "owner"))
            ColistenRoomManager.joinRoom(id, 92001, "reconnected") {}
            ColistenRoomManager.expireOwnerRecovery(id, recovering.recoverUntilMs!! + 1)
            assertNotNull(ColistenRoomManager.getState(id))
            assertFalse(closed)
            val second = ColistenRoomManager.markOwnerDisconnected(id, 92001, "reconnected")!!
            ColistenRoomManager.expireOwnerRecovery(id, second.recoverUntilMs!! + 1)
            assertNull(ColistenRoomManager.getState(id))
            assertTrue(closed)
            assertTrue(events.single().contains("\"type\":\"room_closed\""))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun dismissalNotifiesAndClosesEveryConnection() = runTest {
        val id = room()
        var closed = 0
        val events = mutableListOf<String>()
        ColistenRoomManager.joinRoom(id, 92001, "owner", close = { closed++ }) { events += it }
        ColistenRoomManager.joinRoom(id, 92002, "guest", close = { closed++ }) { events += it }
        ColistenRoomManager.dismissRoomAsOwner(id, "owner")
        assertEquals(2, closed)
        assertEquals(2, events.count { it.contains("room_closed") })
        assertNull(ColistenRoomManager.getState(id))
    }

    @Test fun mobileGuestCommandIsForwardedAndLegacyHostSnapshotApplies() = runTest {
        val id = room()
        try {
            ColistenRoomManager.joinRoom(id, 92002, "guest") {}
            val command = processColistenPlayback(id, 92002, parseClientMessage(
                """{"type":"command","playing":false,"position":999.0,"trackId":1,"trackKey":"srv:1"}""")!!, "guest")
            assertEquals("forwarded", command.status)
            assertEquals(false, command.remoteCommand!!.playing)
            // Pause permission cannot be used to bypass host-only seeking.
            assertNull(command.remoteCommand.position)
            assertTrue(ColistenRoomManager.getState(id)!!.playing)
            val host = processColistenPlayback(id, 92001, parseClientMessage(
                """{"type":"host_state","position":11.5,"playing":false,"queueTrackKeys":["srv:1","srv:2"]}""")!!)
            assertEquals("applied", host.status)
            assertFalse(host.state!!.playing)
            assertEquals(11.5, host.state.positionSeconds)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun restFallbackCannotOverwriteANewerCommandOrGuestPublishHostState() = runTest {
        val id = room()
        try {
            fun packet(seq: Long, playing: Boolean) = ColistenClientMessage(type = "command", senderSessionId = "web",
                senderSeq = seq, commandId = "web:$seq", playing = playing, explicitAction = true)
            assertEquals("applied", processColistenPlayback(id, 92001, packet(2, false)).status)
            assertEquals("out_of_order", processColistenPlayback(id, 92001, packet(1, true)).status)
            assertEquals("duplicate", processColistenPlayback(id, 92001, packet(2, false)).status)
            ColistenRoomManager.joinRoom(id, 92002, "guest") {}
            assertEquals("forbidden", processColistenPlayback(id, 92002, ColistenClientMessage(type = "host_state", playing = true), "guest").status)
            assertFalse(ColistenRoomManager.getState(id)!!.playing)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun distinctCommandIdsWithIdenticalPayloadsAreNotDropped() = runTest {
        val id = room()
        try {
            val first = ColistenClientMessage(type = "command", commandId = "one", position = 0.0)
            assertTrue(ColistenRoomManager.shouldAcceptRemoteCommand(id, 92001, first))
            assertTrue(ColistenRoomManager.shouldAcceptRemoteCommand(id, 92001, first.copy(commandId = "two")))
            assertFalse(ColistenRoomManager.shouldAcceptRemoteCommand(id, 92001, first))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun queueRevisionConflictAndInvalidPositionDoNotMutateState() = runTest {
        val id = room()
        try {
            val before = ColistenRoomManager.getState(id)!!
            val conflict = processColistenPlayback(id, 92001, ColistenClientMessage(type = "command",
                expectedQueueRevision = before.queueRevision + 1, queueTrackKeys = listOf("srv:2")))
            assertEquals("queue_revision_conflict", conflict.status)
            assertEquals("invalid_payload", processColistenPlayback(id, 92001,
                ColistenClientMessage(type = "host_state", position = -1.0)).status)
            assertEquals(before, ColistenRoomManager.getState(id))
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun trackAndQueueIdentitiesStayConsistentForEitherClientRepresentation() = runTest {
        val id = room()
        try {
            assertEquals(listOf(1, 2), ColistenRoomManager.getState(id)!!.queueTrackIds)
            val byId = processColistenPlayback(id, 92001,
                ColistenClientMessage(type = "host_state", trackId = 2, queueTrackIds = listOf(2, 3)))
            assertEquals("srv:2", byId.state!!.trackKey)
            assertEquals(listOf("srv:2", "srv:3"), byId.state.queueTrackKeys)
            val byKey = processColistenPlayback(id, 92001,
                ColistenClientMessage(type = "host_state", trackKey = "srv:3", queueTrackKeys = listOf("srv:3")))
            assertEquals(3, byKey.state!!.trackId)
            assertEquals(listOf(3), byKey.state.queueTrackIds)
            val mismatch = processColistenPlayback(id, 92001,
                ColistenClientMessage(type = "host_state", trackId = 1, trackKey = "srv:2"))
            assertEquals("invalid_payload", mismatch.status)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }

    @Test fun skipPermissionCannotAddATrackOutsideTheRoomQueue() = runTest {
        val id = room()
        try {
            ColistenRoomManager.updateState(id) { it.copy(controlSkipHostOnly = false, controlPauseHostOnly = true) }
            ColistenRoomManager.joinRoom(id, 92002, "guest") {}
            assertEquals("no_effect", processColistenPlayback(id, 92002,
                ColistenClientMessage(type = "command", trackId = 3, trackKey = "srv:3"), "guest").status)
            assertEquals("forwarded", processColistenPlayback(id, 92002,
                ColistenClientMessage(type = "command", trackId = 2, trackKey = "srv:2"), "guest").status)
        } finally { ColistenRoomManager.dismissRoomAsOwner(id) }
    }
}
