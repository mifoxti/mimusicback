package com.example.features.tracks

import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.LocalFileContent
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.utils.io.ByteReadChannel
import java.io.File
import kotlin.math.min

private fun audioContentTypeForFile(file: File): ContentType =
    when (file.extension.lowercase()) {
        "m4a", "mp4" -> ContentType.parse("audio/mp4")
        "wav" -> ContentType.parse("audio/wav")
        else -> ContentType.Audio.MPEG
    }

private data class SatisfiableRange(val start: Long, val endInclusive: Long)

/**
 * Один интервал `bytes=…` (без multipart). Возвращает null, если диапазон не пересекается с файлом.
 */
private fun satisfiableByteRange(spec: String, fileLength: Long): SatisfiableRange? {
    if (fileLength <= 0L) return null
    val last = fileLength - 1L
    val trimmed = spec.trim()
    if (trimmed.startsWith('-')) {
        val suffixLen = trimmed.removePrefix("-").toLongOrNull() ?: return null
        if (suffixLen <= 0L) return null
        val start = (fileLength - suffixLen).coerceAtLeast(0L)
        return SatisfiableRange(start, last)
    }
    val dash = trimmed.indexOf('-')
    if (dash < 0) return null
    val startPart = trimmed.substring(0, dash).trim()
    val endPart = trimmed.substring(dash + 1).trim()
    val start = if (startPart.isEmpty()) 0L else startPart.toLongOrNull() ?: return null
    if (start < 0 || start >= fileLength) return null
    val endInclusive = if (endPart.isEmpty()) {
        last
    } else {
        endPart.toLongOrNull() ?: return null
    }
    if (endInclusive < start) return null
    val endClamped = min(endInclusive, last)
    return SatisfiableRange(start, endClamped)
}

/**
 * Streams audio from disk; a single byte range returns 206 and Content-Range.
 * LocalFileContent uses bounded channels, so a browser's open-ended range does
 * not allocate the entire track or reject long recordings at an arbitrary size.
 * Multipart-range не поддерживаем (**400**).
 */
suspend fun ApplicationCall.respondTrackAudioWithOptionalRange(file: File) {
    if (!file.isFile) {
        respond(HttpStatusCode.NotFound)
        return
    }
    val len = file.length()
    if (len == 0L) {
        respond(HttpStatusCode.NotFound)
        return
    }

    response.header(HttpHeaders.AcceptRanges, "bytes")

    val rangeHeader = request.headers[HttpHeaders.Range]
    val audioType = audioContentTypeForFile(file)
    if (rangeHeader.isNullOrBlank()) {
        respond(LocalFileContent(file, audioType))
        return
    }
    if (!rangeHeader.startsWith("bytes=")) {
        respond(LocalFileContent(file, audioType))
        return
    }
    if (',' in rangeHeader) {
        respond(HttpStatusCode.BadRequest)
        return
    }

    val spec = rangeHeader.removePrefix("bytes=").trim()
    val range = satisfiableByteRange(spec, len)
    if (range == null) {
        response.header(HttpHeaders.ContentRange, "bytes */$len")
        respond(HttpStatusCode.RequestedRangeNotSatisfiable)
        return
    }

    response.header(
        HttpHeaders.ContentRange,
        "bytes ${range.start}-${range.endInclusive}/$len",
    )
    val content = LocalFileContent(file, audioType)
    respond(object : OutgoingContent.ReadChannelContent() {
        override val contentType: ContentType = audioType
        override val contentLength: Long = range.endInclusive - range.start + 1L
        override val status: HttpStatusCode = HttpStatusCode.PartialContent

        override fun readFrom(): ByteReadChannel =
            content.readFrom(range.start..range.endInclusive)
    })
}
