package com.example.colisten

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ColistenMessagesTest {

    @Test
    fun parseClientMessage_разбирает_host_state() {
        val raw = """{"type":"host_state","position":12.5,"playing":true}"""
        val msg = parseClientMessage(raw)
        assertNotNull(msg)
        assertEquals("host_state", msg.type)
        assertEquals(12.5, msg.position)
        assertEquals(true, msg.playing)
    }

    @Test
    fun parseClientMessage_невалидный_json_возвращает_null() {
        assertNull(parseClientMessage("{not json"))
    }

    @Test
    fun stateToJson_содержит_поля_комнаты() {
        val json = stateToJson(
            RoomState(
                roomId = "room-1",
                ownerId = 7,
                trackId = 3,
                trackKey = "srv:3",
                positionSeconds = 5.0,
                playing = false,
                participantIds = listOf(7, 8),
                stateVersion = 2L,
            ),
        )
        assertEquals(true, json.contains("room-1"))
        assertEquals(true, json.contains("\"ownerId\":7"))
        assertEquals(true, json.contains("\"trackId\":3"))
        assertEquals(true, json.contains("\"playing\":false"))
        assertEquals("state", Json.parseToJsonElement(json).jsonObject.getValue("type").jsonPrimitive.content)
        assertTrue(json.contains("\"controlPauseHostOnly\":true"))
        assertTrue(json.contains("\"shuffleEnabled\":false"))
    }

    @Test fun ackAlwaysIncludesItsDiscriminator() {
        val json = Json.parseToJsonElement(ackToJson(ColistenCommandAck(status = "duplicate"))).jsonObject
        assertEquals("command_ack", json.getValue("type").jsonPrimitive.content)
    }

    @Test fun legacyMobileMessagesAndUnknownFieldsRemainAccepted() {
        val snapshot = parseClientMessage("""{"type":"host_state","position":12.5,"playing":true,"queueTrackKeys":["srv:1"],"futureField":"ignored"}""")!!
        assertNull(snapshot.senderSessionId)
        assertNull(snapshot.senderSeq)
        assertEquals(listOf("srv:1"), snapshot.queueTrackKeys)
        val guest = parseClientMessage("""{"type":"command","playing":false,"position":7.5}""")!!
        assertEquals(false, guest.playing)
        assertNull(guest.trackId)
    }

    @Test fun serializedSnapshotUsesTimeOfResponse() {
        val encoded = stateToJson(RoomState(roomId = "clock", ownerId = 1, serverTimeMs = 1L))
        val time = Json.parseToJsonElement(encoded).jsonObject.getValue("serverTimeMs").jsonPrimitive.content.toLong()
        assertTrue(time > 1L)
    }
}
