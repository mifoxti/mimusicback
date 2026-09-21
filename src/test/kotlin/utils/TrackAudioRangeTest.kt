package com.example.utils

import com.example.features.tracks.respondTrackAudioWithOptionalRange
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import io.ktor.utils.io.readAvailable
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertEquals

class TrackAudioRangeTest {
    @Test
    fun wavResponseHasCorrectBrowserContentType() = testApplication {
        val audio = File.createTempFile("mimusic-browser-", ".wav")
        try {
            audio.writeText("0123456789")
            application { routing { get("/audio") { call.respondTrackAudioWithOptionalRange(audio) } } }
            val response = client.get("/audio")
            assertEquals(HttpStatusCode.OK, response.status)
            assertEquals("audio/wav", response.headers[HttpHeaders.ContentType])
            assertEquals("bytes", response.headers[HttpHeaders.AcceptRanges])
            assertEquals("0123456789", response.bodyAsText())
        } finally {
            audio.delete()
        }
    }

    @Test
    fun seekingHonorsInclusiveRangesAndSuffixRequests() = testApplication {
        val audio = File.createTempFile("mimusic-browser-", ".mp3")
        try {
            audio.writeText("0123456789")
            application { routing { get("/audio") { call.respondTrackAudioWithOptionalRange(audio) } } }
            for ((request, range, body) in listOf(
                Triple("bytes=2-5", "bytes 2-5/10", "2345"),
                Triple("bytes=6-", "bytes 6-9/10", "6789"),
                Triple("bytes=-3", "bytes 7-9/10", "789"),
                Triple("bytes=7-99", "bytes 7-9/10", "789"),
            )) {
                val response = client.get("/audio") { header(HttpHeaders.Range, request) }
                assertEquals(HttpStatusCode.PartialContent, response.status, request)
                assertEquals(range, response.headers[HttpHeaders.ContentRange], request)
                assertEquals(body.length.toString(), response.headers[HttpHeaders.ContentLength], request)
                assertEquals(body, response.bodyAsText(), request)
            }
        } finally {
            audio.delete()
        }
    }

    @Test
    fun openEndedBrowserRangeStreamsTrackLargerThan64Megabytes() = testApplication {
        val audio = File.createTempFile("mimusic-browser-large-", ".m4a")
        try {
            val length = 64L * 1024 * 1024 + 17
            RandomAccessFile(audio, "rw").use {
                it.setLength(length)
                it.seek(length - 1)
                it.write(42)
            }
            application { routing { get("/audio") { call.respondTrackAudioWithOptionalRange(audio) } } }
            client.prepareGet("/audio") { header(HttpHeaders.Range, "bytes=0-") }.execute { response ->
                assertEquals(HttpStatusCode.PartialContent, response.status)
                assertEquals("audio/mp4", response.headers[HttpHeaders.ContentType])
                assertEquals(length.toString(), response.headers[HttpHeaders.ContentLength])
                assertEquals("bytes 0-${length - 1}/$length", response.headers[HttpHeaders.ContentRange])
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(8192)
                var received = 0L
                var lastByte: Byte = 0
                while (true) {
                    val count = channel.readAvailable(buffer)
                    if (count < 0) break
                    if (count == 0) continue
                    received += count
                    lastByte = buffer[count - 1]
                }
                assertEquals(length, received)
                assertEquals(42.toByte(), lastByte)
            }
        } finally {
            audio.delete()
        }
    }

    @Test
    fun invalidAndMultipleRangesDoNotReadTheFile() = testApplication {
        val audio = File.createTempFile("mimusic-browser-", ".mp3")
        try {
            audio.writeText("0123456789")
            application { routing { get("/audio") { call.respondTrackAudioWithOptionalRange(audio) } } }
            for (range in listOf("bytes=10-", "bytes=7-2", "bytes=-0", "bytes=9999999999999999999999-")) {
                val response = client.get("/audio") { header(HttpHeaders.Range, range) }
                assertEquals(HttpStatusCode.RequestedRangeNotSatisfiable, response.status, range)
                assertEquals("bytes */10", response.headers[HttpHeaders.ContentRange], range)
            }
            val multiple = client.get("/audio") { header(HttpHeaders.Range, "bytes=0-1,3-4") }
            assertEquals(HttpStatusCode.BadRequest, multiple.status)
        } finally {
            audio.delete()
        }
    }
}
