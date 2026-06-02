package com.example.features.admin



import com.example.database.Tracks

import com.example.database.Users

import com.example.services.AdminDeleteTrackResult

import com.example.services.AdminDeleteUserResult

import com.example.services.AdminMediaReplaceResult

import com.example.services.adminDeleteThought

import com.example.services.adminDeleteTrack

import com.example.services.adminDeleteUser

import com.example.services.adminListThoughts

import com.example.services.adminReplaceTrackAudio

import com.example.services.adminReplaceTrackCover

import com.example.services.AdminCreateTrackResult

import com.example.services.adminCreateTrackForUser
import com.example.services.adminProbeAudioCoverBase64
import com.example.services.adminProbeAudioMetadata

import com.example.services.adminSearchUsers

import com.example.services.AdminNotificationAttachment
import com.example.services.adminGenerateInviteKeys
import com.example.services.adminListInviteKeys
import com.example.services.adminReplaceUserAvatar
import com.example.services.adminResolveNotificationRecipients
import com.example.services.adminRevokeInviteKey
import com.example.services.adminSendNotificationsToRecipients
import com.example.services.ensureInviteKeyHolderReady
import com.example.services.adminDeleteNotification
import com.example.services.adminDeleteNotificationBroadcast
import com.example.services.adminListAdminNotifications
import com.example.services.persistAdminNotificationImage
import java.util.UUID

import com.example.services.adminUpdateThought

import com.example.services.adminUpdateTrack

import com.example.services.adminUpdateUser

import com.example.services.deleteAvatarFile

import com.example.services.uploadMaxBytesForAdmin

import com.example.config.getenv

import com.example.utils.deleteTrackMediaFiles

import com.example.utils.artistsDisplay
import com.example.utils.primaryArtist
import com.example.utils.readAtMostBytesStrict

import com.example.utils.requireAdmin

import com.example.features.upload.isAllowedImageContentType

import com.example.features.upload.receiveMultipartSingleFile

import com.example.features.upload.receivePngFromMultipartOrRespond

import com.example.config.uploadMaxBytes

import kotlinx.coroutines.CoroutineScope

import kotlinx.coroutines.Dispatchers

import kotlinx.coroutines.launch

import io.ktor.http.*

import io.ktor.http.content.*

import io.ktor.server.application.*

import io.ktor.server.request.*

import io.ktor.server.response.*

import io.ktor.server.routing.*

import org.jetbrains.exposed.sql.SortOrder

import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq

import org.jetbrains.exposed.sql.selectAll

import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction

import java.io.InputStream



fun Application.configureAdminRouting() {

    routing {

        get("/admin") {

            call.respondRedirect("/admin/", permanent = false)

        }

        get("/admin/") {

            serveAdminHtml(call)

        }



        route("/admin/api") {

            post("/login") {

                val body = try {

                    call.receive<AdminLoginReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@post

                }

                val expected = getenv("ADMIN_PANEL_PASSWORD")?.trim().orEmpty()

                if (expected.isEmpty() || body.password.trim() != expected) {

                    call.respond(HttpStatusCode.Unauthorized, mapOf("error" to "Invalid password"))

                    return@post

                }

                call.respond(AdminOkRemote())

            }



            get("/tracks") {

                if (!call.requireAdmin()) return@get

                call.respond(loadAdminTracks(moderationOnly = false, call))

            }



            get("/tracks/moderation") {

                if (!call.requireAdmin()) return@get

                call.respond(loadAdminTracks(moderationOnly = true, call))

            }



            get("/users") {

                if (!call.requireAdmin()) return@get

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200

                val rows = newSuspendedTransaction {

                    Users.selectAll()

                        .orderBy(Users.id to SortOrder.DESC)

                        .limit(limit)

                        .map { row ->

                            val id = row[Users.id]

                            AdminUserRowRemote(

                                id = id,

                                nickname = row[Users.nickname],

                                email = row[Users.email],

                                isAdmin = row[Users.isAdmin] == true,

                                avatarUrl = "/users/$id/avatar",

                            )

                        }

                }

                call.respond(rows)

            }



            get("/users/search") {

                if (!call.requireAdmin()) return@get

                val q = call.request.queryParameters["q"].orEmpty()

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 50) ?: 20

                val rows = adminSearchUsers(q, limit).map { (id, nick) ->

                    AdminUserSearchRowRemote(id = id, nickname = nick)

                }

                call.respond(rows)

            }



            get("/thoughts") {

                if (!call.requireAdmin()) return@get

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200

                val rows = adminListThoughts(limit).map { t ->

                    AdminThoughtRowRemote(

                        id = t.id,

                        authorUserId = t.authorUserId,

                        authorNickname = t.authorNickname,

                        bodyText = t.bodyText,

                        attachmentType = t.attachmentType,

                        attachmentTrackId = t.attachmentTrackId,

                        attachmentPlaylistId = t.attachmentPlaylistId,

                        createdAt = t.createdAt,

                    )

                }

                call.respond(rows)

            }



            post("/tracks/probe") {
                if (!call.requireAdmin()) return@post
                val maxBytes = uploadMaxBytesForAdmin()
                val multipart = call.receiveMultipart()
                var audioBytes: ByteArray? = null
                var tooLarge: String? = null
                multipart.forEachPart { part ->
                    when (part) {
                        is PartData.FileItem -> {
                            if (part.name == "file" || part.name == "audio" || audioBytes == null) {
                                val stream = part.streamProvider()
                                audioBytes = try {
                                    stream.use { it.readAtMostBytesStrict(maxBytes) }
                                } catch (e: IllegalArgumentException) {
                                    tooLarge = e.message ?: "File too large"
                                    null
                                }
                            }
                        }
                        else -> Unit
                    }
                    part.dispose()
                }
                if (tooLarge != null) {
                    call.respond(HttpStatusCode.PayloadTooLarge, mapOf("error" to tooLarge))
                    return@post
                }
                val bytes = audioBytes ?: run {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Expected audio file"))
                    return@post
                }
                val meta = adminProbeAudioMetadata(bytes, maxBytes)
                if (meta == null) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Не удалось прочитать метаданные"))
                    return@post
                }
                val (title, artist) = meta
                val coverB64 = adminProbeAudioCoverBase64(bytes, maxBytes)
                call.respond(
                    AdminTrackProbeRemote(
                        title = title,
                        artist = artist,
                        coverBase64 = coverB64,
                    ),
                )
            }

            post("/tracks/upload") {
                if (!call.requireAdmin()) return@post
                val maxBytes = uploadMaxBytesForAdmin()
                val multipart = call.receiveMultipart()
                var audioBytes: ByteArray? = null
                var uploaderUserId: Long? = null
                var title: String? = null
                var artist: String? = null
                var tooLarge: String? = null
                multipart.forEachPart { part ->
                    when (part) {
                        is PartData.FileItem -> {
                            if (part.name == "file" || part.name == "audio" || audioBytes == null) {
                                val stream = part.streamProvider()
                                audioBytes = try {
                                    stream.use { it.readAtMostBytesStrict(maxBytes) }
                                } catch (e: IllegalArgumentException) {
                                    tooLarge = e.message ?: "File too large"
                                    null
                                }
                            }
                        }
                        is PartData.FormItem -> {
                            when (part.name) {
                                "uploaderUserId" -> uploaderUserId = part.value.trim().toLongOrNull()
                                "title" -> title = part.value.takeIf { it.isNotBlank() }
                                "artist" -> artist = part.value.takeIf { it.isNotBlank() }
                            }
                        }
                        else -> Unit
                    }
                    part.dispose()
                }
                if (tooLarge != null) {
                    call.respond(HttpStatusCode.PayloadTooLarge, mapOf("error" to tooLarge))
                    return@post
                }
                val uid = uploaderUserId ?: run {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "uploaderUserId required"))
                    return@post
                }
                val bytes = audioBytes ?: run {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Expected audio file"))
                    return@post
                }
                when (val outcome = adminCreateTrackForUser(uid, bytes, maxBytes, title, artist)) {
                    AdminCreateTrackResult.UploaderMissing ->
                        call.respond(HttpStatusCode.NotFound, mapOf("error" to "User not found"))
                    is AdminCreateTrackResult.Invalid ->
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to outcome.message))
                    is AdminCreateTrackResult.Ok -> {
                        val row = newSuspendedTransaction {
                            Tracks.selectAll().where { Tracks.id eq outcome.trackId }.singleOrNull()
                        }
                        val title = row?.get(Tracks.title).orEmpty()
                        val artist = row?.get(Tracks.artists).artistsDisplay().ifBlank { null }
                        call.respond(
                            AdminTrackUploadRemote(
                                trackId = outcome.trackId.toInt(),
                                status = "ok",
                                title = title,
                                artist = artist,
                                coverUrl = "/tracks/${outcome.trackId}/cover",
                            ),
                        )
                    }
                }
            }

            patch("/tracks/{id}") {

                if (!call.requireAdmin()) return@patch

                val trackId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid track id"))

                    return@patch

                }

                val body = try {

                    call.receive<AdminTrackPatchReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@patch

                }

                val artists = body.artists ?: body.artist?.let { a ->

                    if (a.isBlank()) emptyList() else listOf(a.trim())

                }

                val ok = adminUpdateTrack(

                    trackId,

                    body.title?.trim(),

                    artists,

                    body.uploaderUserId,

                    body.clearModeration,

                )

                if (!ok) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Track or uploader not found"))

                    return@patch

                }

                call.respond(AdminOkRemote())

            }



            post("/tracks/{id}/cover") {

                if (!call.requireAdmin()) return@post

                val trackId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid track id"))

                    return@post

                }

                val maxBytes = uploadMaxBytesForAdmin()

                val read = call.receiveMultipartSingleFile(maxBytes)

                if (read.tooLargeMessage != null) {

                    call.respond(HttpStatusCode.PayloadTooLarge, read.tooLargeMessage!!)

                    return@post

                }

                val bytes = read.bytes ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Expected multipart file"))

                    return@post

                }

                if (!read.contentType.isAllowedImageContentType()) {

                    call.respond(HttpStatusCode.UnsupportedMediaType, mapOf("error" to "Expected image"))

                    return@post

                }

                when (val outcome = adminReplaceTrackCover(trackId, bytes, maxBytes)) {

                    AdminMediaReplaceResult.Missing ->

                        call.respond(HttpStatusCode.NotFound, mapOf("error" to "Track not found"))

                    is AdminMediaReplaceResult.Invalid ->

                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to outcome.message))

                    AdminMediaReplaceResult.Ok -> call.respond(AdminOkRemote())

                }

            }



            post("/tracks/{id}/audio") {

                if (!call.requireAdmin()) return@post

                val trackId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid track id"))

                    return@post

                }

                val maxBytes = uploadMaxBytesForAdmin()

                val read = call.receiveMultipartSingleFile(maxBytes)

                if (read.tooLargeMessage != null) {

                    call.respond(HttpStatusCode.PayloadTooLarge, read.tooLargeMessage!!)

                    return@post

                }

                val bytes = read.bytes ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Expected multipart file"))

                    return@post

                }

                when (val outcome = adminReplaceTrackAudio(trackId, bytes, maxBytes)) {

                    AdminMediaReplaceResult.Missing ->

                        call.respond(HttpStatusCode.NotFound, mapOf("error" to "Track not found"))

                    is AdminMediaReplaceResult.Invalid ->

                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to outcome.message))

                    AdminMediaReplaceResult.Ok -> call.respond(AdminOkRemote())

                }

            }



            delete("/tracks/{id}") {

                if (!call.requireAdmin()) return@delete

                val trackId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid track id"))

                    return@delete

                }

                when (val outcome = adminDeleteTrack(trackId)) {

                    AdminDeleteTrackResult.Missing ->

                        call.respond(HttpStatusCode.NotFound, mapOf("error" to "Track not found"))

                    is AdminDeleteTrackResult.Deleted -> {

                        deleteTrackMediaFiles(outcome.audioStorageKey, outcome.coverStorageKey)

                        call.respond(HttpStatusCode.NoContent)

                    }

                }

            }



            patch("/users/{id}") {

                if (!call.requireAdmin()) return@patch

                val userId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid user id"))

                    return@patch

                }

                val body = try {

                    call.receive<AdminUserPatchReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@patch

                }

                val ok = adminUpdateUser(userId, body.nickname?.trim(), body.bio?.trim(), body.isAdmin)

                if (!ok) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "User not found or protected"))

                    return@patch

                }

                call.respond(AdminOkRemote())

            }



            delete("/users/{id}") {

                if (!call.requireAdmin()) return@delete

                val userId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid user id"))

                    return@delete

                }

                when (val outcome = adminDeleteUser(userId)) {

                    AdminDeleteUserResult.Missing ->

                        call.respond(HttpStatusCode.NotFound, mapOf("error" to "User not found"))

                    AdminDeleteUserResult.Protected ->

                        call.respond(HttpStatusCode.Forbidden, mapOf("error" to "System user cannot be deleted"))

                    is AdminDeleteUserResult.Deleted -> {

                        deleteAvatarFile(outcome.avatarStorageKey)

                        call.respond(

                            AdminDeleteUserRemote(

                                tracksSentToModeration = outcome.tracksSentToModeration,

                            ),

                        )

                    }

                }

            }



            patch("/thoughts/{id}") {

                if (!call.requireAdmin()) return@patch

                val thoughtId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid thought id"))

                    return@patch

                }

                val body = try {

                    call.receive<AdminThoughtPatchReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@patch

                }

                val ok = adminUpdateThought(

                    thoughtId,

                    body.bodyText,

                    body.attachmentType,

                    body.attachmentTrackId,

                    body.attachmentPlaylistId,

                )

                if (!ok) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Thought not found"))

                    return@patch

                }

                call.respond(AdminOkRemote())

            }



            delete("/thoughts/{id}") {

                if (!call.requireAdmin()) return@delete

                val thoughtId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid thought id"))

                    return@delete

                }

                if (!adminDeleteThought(thoughtId)) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Thought not found"))

                    return@delete

                }

                call.respond(HttpStatusCode.NoContent)

            }



            post("/notifications/upload-image") {

                if (!call.requireAdmin()) return@post

                val maxBytes = uploadMaxBytes()

                val png = call.receivePngFromMultipartOrRespond(maxBytes) ?: return@post

                val url = persistAdminNotificationImage(png)

                call.respond(AdminNotificationImageRemote(imageUrl = url))

            }



            post("/notifications/send") {

                if (!call.requireAdmin()) return@post

                val body = try {

                    call.receive<AdminNotificationSendReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@post

                }

                val title = body.title.trim()

                val text = body.body.trim()

                if (title.isEmpty() || text.isEmpty()) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "title and body required"))

                    return@post

                }

                val ids = buildList {

                    body.recipientUserId?.let { add(it) }

                    body.recipientUserIds?.let { addAll(it) }

                }

                val resolved = adminResolveNotificationRecipients(ids.ifEmpty { null }, body.broadcast)

                if (resolved.valid.isEmpty()) {

                    val hint = if (resolved.invalid.isNotEmpty()) {
                        "No valid recipients; unknown ids: ${resolved.invalid.joinToString()}"
                    } else {
                        "No recipients"
                    }

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to hint))

                    return@post

                }

                val attachment = AdminNotificationAttachment(

                    imageUrl = body.imageUrl?.trim()?.takeIf { it.isNotEmpty() },

                    trackId = body.trackId,

                    playlistId = body.playlistId,

                )

                val batchId = UUID.randomUUID().toString()

                val recipients = resolved.valid

                val async = body.broadcast && recipients.size > 100

                if (async) {

                    CoroutineScope(Dispatchers.IO).launch {

                        adminSendNotificationsToRecipients(title, text, recipients, attachment, batchId)

                    }

                    call.respond(
                        AdminNotificationSendRemote(
                            sent = recipients.size,
                            async = true,
                            broadcastId = batchId,
                            invalidRecipientIds = resolved.invalid,
                            failedUserIds = emptyList(),
                            requestedCount = ids.size,
                        ),
                    )

                } else {

                    val result = adminSendNotificationsToRecipients(title, text, recipients, attachment, batchId)

                    call.respond(
                        AdminNotificationSendRemote(
                            sent = result.sent,
                            async = false,
                            broadcastId = batchId,
                            invalidRecipientIds = resolved.invalid,
                            failedUserIds = result.failedUserIds,
                            requestedCount = ids.size,
                        ),
                    )

                }

            }



            get("/notifications") {

                if (!call.requireAdmin()) return@get

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200

                val rows = adminListAdminNotifications(limit).map { r ->

                    AdminNotificationHistoryRowRemote(

                        id = r.id,

                        broadcastId = r.broadcastId,

                        recipientUserId = r.recipientUserId,

                        recipientNickname = r.recipientNickname,

                        title = r.title,

                        body = r.body,

                        read = r.read,

                        createdAt = r.createdAt,

                    )

                }

                call.respond(rows)

            }



            delete("/notifications/{id}") {

                if (!call.requireAdmin()) return@delete

                val nid = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid id"))

                    return@delete

                }

                if (!adminDeleteNotification(nid)) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Not found"))

                    return@delete

                }

                call.respond(HttpStatusCode.NoContent)

            }



            delete("/notifications/batch/{broadcastId}") {

                if (!call.requireAdmin()) return@delete

                val bid = call.parameters["broadcastId"]?.trim().orEmpty()

                if (bid.isEmpty()) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid broadcast id"))

                    return@delete

                }

                val deleted = adminDeleteNotificationBroadcast(bid)

                call.respond(AdminNotificationBatchDeleteRemote(deleted = deleted))

            }



            get("/invite-keys") {

                if (!call.requireAdmin()) return@get

                ensureInviteKeyHolderReady()

                val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200

                val includeRevoked = call.request.queryParameters["includeRevoked"] == "true"

                val rows = adminListInviteKeys(limit, includeRevoked).map { k ->

                    AdminInviteKeyRowRemote(

                        id = k.id,

                        keyCode = k.keyCode,

                        issuedByUserId = k.issuedByUserId,

                        issuedByNickname = k.issuedByNickname,

                        issuedByAvatarUrl = k.issuedByAvatarUrl,

                        createdAt = k.createdAt,

                        revokedAt = k.revokedAt,

                        redeemedAt = k.redeemedAt,

                        redeemedByUserId = k.redeemedByUserId,

                        redeemedByNickname = k.redeemedByNickname,

                        notes = k.notes,

                    )

                }

                call.respond(rows)

            }



            post("/invite-keys/generate") {

                if (!call.requireAdmin()) return@post

                ensureInviteKeyHolderReady()

                val body = try {

                    call.receive<AdminInviteGenerateReceive>()

                } catch (_: Exception) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))

                    return@post

                }

                val issuerId = body.issuedByUserId ?: run {

                    newSuspendedTransaction {

                        Users.selectAll().where { Users.nickname eq "mifoxti" }.singleOrNull()?.get(Users.id)

                    }

                }

                if (issuerId == null) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "issuedByUserId required"))

                    return@post

                }

                val keys = adminGenerateInviteKeys(body.count, issuerId)

                if (keys.isEmpty()) {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Could not generate keys"))

                    return@post

                }

                call.respond(AdminInviteGenerateRemote(keys = keys))

            }



            post("/invite-keys/{id}/revoke") {

                if (!call.requireAdmin()) return@post

                val keyId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid id"))

                    return@post

                }

                if (!adminRevokeInviteKey(keyId)) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "Key not found"))

                    return@post

                }

                call.respond(AdminOkRemote())

            }



            post("/users/{id}/avatar") {

                if (!call.requireAdmin()) return@post

                val userId = call.parameters["id"]?.toLongOrNull() ?: run {

                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid user id"))

                    return@post

                }

                val maxBytes = uploadMaxBytes()

                val png = call.receivePngFromMultipartOrRespond(maxBytes) ?: return@post

                if (!adminReplaceUserAvatar(userId, png)) {

                    call.respond(HttpStatusCode.NotFound, mapOf("error" to "User not found"))

                    return@post

                }

                call.respond(AdminOkRemote())

            }

        }

    }

}



private suspend fun loadAdminTracks(moderationOnly: Boolean, call: ApplicationCall): List<AdminTrackRowRemote> {

    val limit = call.request.queryParameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 200

    return newSuspendedTransaction {

        val query = Tracks.selectAll().orderBy(Tracks.id to SortOrder.DESC)

        val rows = if (moderationOnly) {

            query.where { Tracks.moderationPending eq true }.limit(limit)

        } else {

            query.limit(limit)

        }

        rows.map { row ->

            val uid = row[Tracks.uploaderUserId]

            val nick = Users.selectAll().where { Users.id eq uid }.singleOrNull()?.get(Users.nickname)

            val id = row[Tracks.id]

            val artistList = row[Tracks.artists].orEmpty()

            AdminTrackRowRemote(

                id = id,

                title = row[Tracks.title],

                artists = artistList,

                artist = artistList.artistsDisplay().ifBlank { null },

                uploaderUserId = uid,

                uploaderNickname = nick,

                coverUrl = "/tracks/$id/cover",

                moderationPending = row[Tracks.moderationPending],

                previousUploaderLabel = row[Tracks.previousUploaderLabel],

            )

        }

    }

}



private suspend fun serveAdminHtml(call: ApplicationCall) {

    val stream: InputStream = Application::class.java.classLoader.getResourceAsStream("admin/index.html")

        ?: run {

            call.respond(HttpStatusCode.NotFound, "admin/index.html missing")

            return

        }

    stream.use {

        call.respondBytes(it.readBytes(), ContentType.Text.Html)

    }

}

