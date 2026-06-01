package com.example.features.upload

import com.example.utils.SafeImage
import com.example.utils.readAtMostBytesStrict
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*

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
