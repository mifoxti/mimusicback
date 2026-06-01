package com.example.features.upload

import com.example.utils.SafeImage
import com.example.utils.readAtMostBytesStrict
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.util.cio.writeChannel
import io.ktor.utils.io.copyAndClose
import java.io.File

private val allowedImageContentTypes = setOf(
    ContentType.Image.JPEG,
    ContentType.Image.PNG,
    ContentType.Image.GIF,
    ContentType.parse("image/webp"),
)

fun ContentType?.isAllowedImageContentType(): Boolean {
    if (this == null) return false
    return allowedImageContentTypes.any { it.match(this) }
}

data class MultipartSingleFileRead(
    val bytes: ByteArray?,
    val contentType: ContentType?,
    val tooLargeMessage: String?,
)

/** Одна file-часть с именем `file` (или первая file-часть), не больше [maxBytes] байт. */
suspend fun ApplicationCall.receiveMultipartSingleFile(maxBytes: Int): MultipartSingleFileRead {
    val multipart = receiveMultipart()
    var fileBytes: ByteArray? = null
    var contentType: ContentType? = null
    var uploadTooLargeMessage: String? = null
    multipart.forEachPart { part ->
        if (part is PartData.FileItem && (part.name == "file" || fileBytes == null)) {
            contentType = part.contentType
            fileBytes = try {
                part.streamProvider().use { it.readAtMostBytesStrict(maxBytes) }
            } catch (e: IllegalArgumentException) {
                part.dispose()
                uploadTooLargeMessage = e.message ?: "File too large"
                return@forEachPart
            }
        }
        part.dispose()
    }
    return MultipartSingleFileRead(fileBytes, contentType, uploadTooLargeMessage)
}

data class MultipartFileToDiskRead(
    val bytesWritten: Long,
    val contentType: ContentType?,
    val tooLargeMessage: String?,
)

/** Одна file-часть → [dest] через ByteReadChannel (Ktor 3), без загрузки всего APK в RAM. */
suspend fun ApplicationCall.receiveMultipartSingleFileToDisk(
    maxBytes: Int,
    dest: File,
): MultipartFileToDiskRead {
    var bytesWritten = 0L
    var contentType: ContentType? = null
    var uploadTooLargeMessage: String? = null
    var wrote = false
    val maxBytesLong = maxBytes.toLong()
    receiveMultipart(formFieldLimit = maxBytesLong + 1L).forEachPart { part ->
        if (part is PartData.FileItem && (part.name == "file" || !wrote)) {
            contentType = part.contentType
            try {
                dest.parentFile?.mkdirs()
                if (dest.exists()) dest.delete()
                part.provider().copyAndClose(dest.writeChannel())
                bytesWritten = dest.length()
                wrote = true
                if (bytesWritten > maxBytesLong) {
                    dest.delete()
                    bytesWritten = 0
                    uploadTooLargeMessage =
                        "Файл больше допустимого размера ($maxBytes байт)"
                }
            } catch (e: Exception) {
                dest.delete()
                uploadTooLargeMessage = e.message ?: "Ошибка приёма файла"
            } finally {
                part.dispose()
            }
        } else {
            part.dispose()
        }
    }
    return MultipartFileToDiskRead(bytesWritten, contentType, uploadTooLargeMessage)
}

suspend fun ApplicationCall.receivePngFromMultipartOrRespond(maxBytes: Int): ByteArray? {
    val r = receiveMultipartSingleFile(maxBytes)
    if (r.tooLargeMessage != null) {
        respond(HttpStatusCode.PayloadTooLarge, r.tooLargeMessage)
        return null
    }
    val bytes = r.bytes ?: run {
        respond(HttpStatusCode.BadRequest, "Expected multipart part \"file\"")
        return null
    }
    if (!r.contentType.isAllowedImageContentType()) {
        respond(HttpStatusCode.UnsupportedMediaType, "Ожидается изображение (jpeg/png/gif/webp)")
        return null
    }
    return try {
        SafeImage.rasterToLosslessPngBytes(bytes, maxBytes)
    } catch (e: Exception) {
        respond(HttpStatusCode.BadRequest, e.message ?: "Некорректное изображение")
        null
    }
}
