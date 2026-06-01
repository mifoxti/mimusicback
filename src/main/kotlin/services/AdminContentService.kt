package com.example.services



import com.example.database.AlbumGenres

import com.example.database.AlbumTracks

import com.example.database.Albums

import com.example.database.AuthSessions

import com.example.database.Comments

import com.example.database.FriendRequests

import com.example.database.Friendships

import com.example.database.InviteKeys

import com.example.database.ListenEvents

import com.example.database.Notifications

import com.example.database.PlaylistLikes

import com.example.database.PlaylistTracks

import com.example.database.Playlists

import com.example.database.RecommendationEvents

import com.example.database.ThoughtLikes

import com.example.database.Thoughts

import com.example.database.TrackGenres

import com.example.database.TrackLikes

import com.example.database.Tracks

import com.example.database.UserGenrePreferences

import com.example.database.UserNowPlaying

import com.example.database.UserPresence

import com.example.database.Users

import com.example.config.fileStorageRoot

import com.example.database.ensureBootstrapUploaderUserId

import com.example.utils.deleteTrackMediaFiles
import com.example.utils.parseArtistsField
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

import kotlinx.serialization.Serializable

import kotlinx.serialization.encodeToString

import kotlinx.serialization.json.Json

import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList


import org.jetbrains.exposed.sql.SqlExpressionBuilder.like

import org.jetbrains.exposed.sql.and

import org.jetbrains.exposed.sql.lowerCase

import org.jetbrains.exposed.sql.or

import org.jetbrains.exposed.sql.selectAll

import org.jetbrains.exposed.sql.deleteWhere

import org.jetbrains.exposed.sql.insert

import org.jetbrains.exposed.sql.update

import org.jetbrains.exposed.sql.transactions.transaction

import java.io.File

import java.time.OffsetDateTime



private val PROTECTED_NICKNAMES = setOf("__scanner_uploader__", "__invite_key_holder__")



const val NOTIFICATION_TYPE_ADMIN_MESSAGE = 30



@Serializable

data class AdminNotificationPayload(
    val title: String,
    val body: String,
    val imageUrl: String? = null,
    val trackId: Long? = null,
    val playlistId: Long? = null,
)

data class AdminNotificationAttachment(
    val imageUrl: String? = null,
    val trackId: Long? = null,
    val playlistId: Long? = null,
)



sealed class AdminDeleteTrackResult {

    data object Missing : AdminDeleteTrackResult()

    data class Deleted(val audioStorageKey: String?, val coverStorageKey: String?) : AdminDeleteTrackResult()

}



sealed class AdminDeleteUserResult {

    data object Missing : AdminDeleteUserResult()

    data object Protected : AdminDeleteUserResult()

    data class Deleted(

        val avatarStorageKey: String?,

        val tracksSentToModeration: Int,

    ) : AdminDeleteUserResult()

}



fun adminDeleteTrack(trackId: Long): AdminDeleteTrackResult =

    transaction { deleteTrackRow(trackId) }



private fun deleteTrackRow(trackId: Long): AdminDeleteTrackResult {

    val row = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()

        ?: return AdminDeleteTrackResult.Missing

    val audio = row[Tracks.audioStorageKey]

    val cover = row[Tracks.coverStorageKey]

    ListenEvents.deleteWhere { ListenEvents.trackId eq trackId }

    UserNowPlaying.update({ UserNowPlaying.trackId eq trackId }) {

        it[UserNowPlaying.trackId] = null

    }

    TrackGenres.deleteWhere { TrackGenres.trackId eq trackId }

    TrackLikes.deleteWhere { TrackLikes.trackId eq trackId }

    PlaylistTracks.deleteWhere { PlaylistTracks.trackId eq trackId }

    AlbumTracks.deleteWhere { AlbumTracks.trackId eq trackId }

    Thoughts.update({ Thoughts.attachmentTrackId eq trackId }) {

        it[attachmentTrackId] = null

    }

    RecommendationEvents.deleteWhere {

        (RecommendationEvents.targetType.lowerCase() eq "track") and

            (RecommendationEvents.targetId eq trackId)

    }

    Tracks.deleteWhere { Tracks.id eq trackId }

    return AdminDeleteTrackResult.Deleted(audio, cover)

}



fun adminDeleteUser(userId: Long): AdminDeleteUserResult = transaction {

    val row = Users.selectAll().where { Users.id eq userId }.singleOrNull()

        ?: return@transaction AdminDeleteUserResult.Missing

    if (row[Users.nickname] in PROTECTED_NICKNAMES) {

        return@transaction AdminDeleteUserResult.Protected

    }

    val avatarKey = row[Users.avatarStorageKey]

    val nickname = row[Users.nickname]

    val holderId = ensureBootstrapUploaderUserId()



    val moderated = Tracks.update({ Tracks.uploaderUserId eq userId }) {

        it[Tracks.uploaderUserId] = holderId

        it[Tracks.moderationPending] = true

        it[Tracks.previousUploaderLabel] = nickname

        it[Tracks.updatedAt] = OffsetDateTime.now()

    }



    val playlistIds = Playlists.selectAll().where { Playlists.userId eq userId }.map { it[Playlists.id] }

    for (pid in playlistIds) {

        PlaylistTracks.deleteWhere { PlaylistTracks.playlistId eq pid }

        PlaylistLikes.deleteWhere { PlaylistLikes.playlistId eq pid }

        Thoughts.update({ Thoughts.attachmentPlaylistId eq pid }) {

            it[attachmentPlaylistId] = null

        }

        Playlists.deleteWhere { Playlists.id eq pid }

    }



    val albumIds = Albums.selectAll().where { Albums.userId eq userId }.map { it[Albums.id] }

    for (aid in albumIds) {

        AlbumGenres.deleteWhere { AlbumGenres.albumId eq aid }

        AlbumTracks.deleteWhere { AlbumTracks.albumId eq aid }

        Albums.deleteWhere { Albums.id eq aid }

    }



    val thoughtIds = Thoughts.selectAll().where { Thoughts.authorUserId eq userId }.map { it[Thoughts.id] }

    for (tid in thoughtIds) {

        Comments.deleteWhere { Comments.thoughtId eq tid }

        ThoughtLikes.deleteWhere { ThoughtLikes.thoughtId eq tid }

        Thoughts.deleteWhere { Thoughts.id eq tid }

    }

    Comments.deleteWhere { Comments.authorUserId eq userId }



    FriendRequests.deleteWhere {

        (FriendRequests.fromUserId eq userId) or (FriendRequests.toUserId eq userId)

    }

    Friendships.deleteWhere {

        (Friendships.userLow eq userId) or (Friendships.userHigh eq userId)

    }

    Notifications.deleteWhere {

        (Notifications.recipientUserId eq userId) or (Notifications.actorUserId eq userId)

    }

    TrackLikes.deleteWhere { TrackLikes.userId eq userId }

    PlaylistLikes.deleteWhere { PlaylistLikes.userId eq userId }

    UserGenrePreferences.deleteWhere { UserGenrePreferences.userId eq userId }

    ListenEvents.deleteWhere { ListenEvents.userId eq userId }

    AuthSessions.deleteWhere { AuthSessions.userId eq userId }

    UserPresence.deleteWhere { UserPresence.userId eq userId }

    UserNowPlaying.deleteWhere { UserNowPlaying.userId eq userId }

    InviteKeys.deleteWhere { InviteKeys.creatorUserId eq userId }



    Users.deleteWhere { Users.id eq userId }

    AdminDeleteUserResult.Deleted(avatarKey, moderated)

}



fun adminUpdateTrack(

    trackId: Long,

    title: String?,

    artists: List<String>?,

    uploaderUserId: Long?,

    clearModeration: Boolean?,

): Boolean = transaction {

    if (Tracks.selectAll().where { Tracks.id eq trackId }.none()) return@transaction false

    if (uploaderUserId != null) {

        if (Users.selectAll().where { Users.id eq uploaderUserId }.none()) return@transaction false

    }

    Tracks.update({ Tracks.id eq trackId }) {

        if (title != null && title.isNotEmpty()) it[Tracks.title] = title

        if (artists != null) {

            it[Tracks.artists] = artists.map { a -> a.trim() }.filter { a -> a.isNotEmpty() }

        }

        if (uploaderUserId != null) it[Tracks.uploaderUserId] = uploaderUserId

        if (clearModeration == true) {

            it[Tracks.moderationPending] = false

            it[Tracks.previousUploaderLabel] = null

        }

        it[Tracks.updatedAt] = OffsetDateTime.now()

    }

    true

}



/** @deprecated use [adminUpdateTrack] */

fun adminUpdateTrackMetadata(trackId: Long, title: String?, artist: String?): Boolean {

    val artists = if (artist != null) parseArtistsField(artist) else null

    return adminUpdateTrack(trackId, title, artists, null, null)

}



fun adminUpdateUser(userId: Long, nickname: String?, bio: String?, isAdmin: Boolean?): Boolean = transaction {

    val row = Users.selectAll().where { Users.id eq userId }.singleOrNull() ?: return@transaction false

    if (row[Users.nickname] in PROTECTED_NICKNAMES && nickname != null && nickname != row[Users.nickname]) {

        return@transaction false

    }

    Users.update({ Users.id eq userId }) {

        if (nickname != null && nickname.isNotEmpty()) it[Users.nickname] = nickname

        if (bio != null) it[Users.bio] = bio.ifEmpty { null }

        if (isAdmin != null) it[Users.isAdmin] = isAdmin

        it[Users.updatedAt] = OffsetDateTime.now()

    }

    true

}



fun adminSearchUsers(query: String, limit: Int): List<Pair<Long, String>> = transaction {

    val q = query.trim()

    if (q.isEmpty()) return@transaction emptyList()

    val pattern = "%${q.lowercase()}%"

    Users.selectAll()

        .where { Users.nickname.lowerCase() like pattern }

        .limit(limit)

        .map { it[Users.id] to it[Users.nickname] }

}



data class AdminThoughtRow(

    val id: Long,

    val authorUserId: Long,

    val authorNickname: String?,

    val bodyText: String?,

    val attachmentType: Int?,

    val attachmentTrackId: Long?,

    val attachmentPlaylistId: Long?,

    val createdAt: String?,

)



fun adminListThoughts(limit: Int): List<AdminThoughtRow> = transaction {

    Thoughts.selectAll()

        .orderBy(Thoughts.id to org.jetbrains.exposed.sql.SortOrder.DESC)

        .limit(limit)

        .map { row ->

            val aid = row[Thoughts.authorUserId]

            val nick = Users.selectAll().where { Users.id eq aid }.singleOrNull()?.get(Users.nickname)

            AdminThoughtRow(

                id = row[Thoughts.id],

                authorUserId = aid,

                authorNickname = nick,

                bodyText = row[Thoughts.bodyText],

                attachmentType = row[Thoughts.attachmentType],

                attachmentTrackId = row[Thoughts.attachmentTrackId],

                attachmentPlaylistId = row[Thoughts.attachmentPlaylistId],

                createdAt = row[Thoughts.createdAt]?.toString(),

            )

        }

}



fun adminUpdateThought(

    thoughtId: Long,

    bodyText: String?,

    attachmentType: Int?,

    attachmentTrackId: Long?,

    attachmentPlaylistId: Long?,

): Boolean = transaction {

    if (Thoughts.selectAll().where { Thoughts.id eq thoughtId }.none()) return@transaction false

    Thoughts.update({ Thoughts.id eq thoughtId }) {

        if (bodyText != null) it[Thoughts.bodyText] = bodyText.ifEmpty { null }

        if (attachmentType != null) {
            it[Thoughts.attachmentType] = attachmentType
            if (attachmentType == 0) {
                it[Thoughts.attachmentTrackId] = null
                it[Thoughts.attachmentPlaylistId] = null
            }
        }

        if (attachmentTrackId != null) it[Thoughts.attachmentTrackId] = attachmentTrackId

        if (attachmentPlaylistId != null) it[Thoughts.attachmentPlaylistId] = attachmentPlaylistId

        it[Thoughts.updatedAt] = OffsetDateTime.now()

    }

    true

}



fun adminDeleteThought(thoughtId: Long): Boolean = transaction {

    if (Thoughts.selectAll().where { Thoughts.id eq thoughtId }.none()) return@transaction false

    Comments.deleteWhere { Comments.thoughtId eq thoughtId }

    ThoughtLikes.deleteWhere { ThoughtLikes.thoughtId eq thoughtId }

    Thoughts.deleteWhere { Thoughts.id eq thoughtId }

    true

}



fun adminCountNotificationRecipients(recipientUserIds: List<Long>?, broadcast: Boolean): Int =
    adminResolveNotificationRecipients(recipientUserIds, broadcast).valid.size

data class ResolvedNotificationRecipients(
    val valid: List<Long>,
    val invalid: List<Long>,
)

fun adminResolveNotificationRecipients(
    recipientUserIds: List<Long>?,
    broadcast: Boolean,
): ResolvedNotificationRecipients = transaction {
    when {
        broadcast -> {
            val all = Users.selectAll()
                .filter { !it[Users.nickname].startsWith("__") }
                .map { it[Users.id] }
            ResolvedNotificationRecipients(valid = all, invalid = emptyList())
        }
        !recipientUserIds.isNullOrEmpty() -> {
            val requested = recipientUserIds.distinct()
            val existing = Users.selectAll()
                .where { Users.id inList requested }
                .map { it[Users.id] }
                .toSet()
            ResolvedNotificationRecipients(
                valid = requested.filter { it in existing },
                invalid = requested.filter { it !in existing },
            )
        }
        else -> ResolvedNotificationRecipients(emptyList(), emptyList())
    }
}

data class AdminSendNotificationsResult(
    val sent: Int,
    val failedUserIds: List<Long>,
)

fun adminSendNotificationsToRecipients(
    title: String,
    body: String,
    recipients: List<Long>,
    attachment: AdminNotificationAttachment = AdminNotificationAttachment(),
    broadcastId: String = java.util.UUID.randomUUID().toString(),
): AdminSendNotificationsResult {
    if (recipients.isEmpty()) return AdminSendNotificationsResult(0, emptyList())
    val payload = Json.encodeToString(
        AdminNotificationPayload(
            title = title.trim(),
            body = body.trim(),
            imageUrl = attachment.imageUrl,
            trackId = attachment.trackId,
            playlistId = attachment.playlistId,
        ),
    )
    val entityRef = "admin_message"
    val entityId = attachment.trackId ?: attachment.playlistId
    val now = OffsetDateTime.now()
    var sent = 0
    val failed = mutableListOf<Long>()
    recipients.forEach { uid ->
        try {
            val notificationId = transaction {
                Notifications.insert {
                    it[Notifications.recipientUserId] = uid
                    it[Notifications.actorUserId] = null
                    it[Notifications.type] = NOTIFICATION_TYPE_ADMIN_MESSAGE
                    it[Notifications.entityRef] = entityRef
                    it[Notifications.entityId] = entityId
                    it[Notifications.payloadJson] = payload
                    it[Notifications.broadcastId] = broadcastId
                    it[Notifications.readAt] = null
                    it[Notifications.createdAt] = now
                }[Notifications.id]
            }
            CoroutineScope(Dispatchers.IO).launch {
                sendPushForStoredNotification(
                    recipientUserId = uid,
                    notificationType = NOTIFICATION_TYPE_ADMIN_MESSAGE,
                    actorUserId = null,
                    entityRef = entityRef,
                    notificationId = notificationId,
                    payloadJson = payload,
                )
            }
            sent++
        } catch (e: Exception) {
            failed.add(uid)
            org.slf4j.LoggerFactory.getLogger("AdminNotifications")
                .error("Failed to insert notification for user {}", uid, e)
        }
    }
  if (failed.isNotEmpty()) {
        org.slf4j.LoggerFactory.getLogger("AdminNotifications")
            .warn("Notification insert failed for users: {}", failed)
    }
    return AdminSendNotificationsResult(sent, failed)
}

data class AdminNotificationHistoryRow(
    val id: Long,
    val broadcastId: String?,
    val recipientUserId: Long?,
    val recipientNickname: String?,
    val title: String,
    val body: String,
    val read: Boolean,
    val createdAt: String?,
)

private fun parseAdminPayload(payload: String?): Pair<String, String> {
    if (payload.isNullOrBlank()) return "" to ""
    return try {
        val p = Json.decodeFromString<AdminNotificationPayload>(payload)
        p.title to p.body
    } catch (_: Exception) {
        "" to payload.take(120)
    }
}

fun adminListAdminNotifications(limit: Int): List<AdminNotificationHistoryRow> = transaction {
    val rows = Notifications.selectAll()
        .where { Notifications.type eq NOTIFICATION_TYPE_ADMIN_MESSAGE }
        .orderBy(Notifications.id to org.jetbrains.exposed.sql.SortOrder.DESC)
        .limit(limit)
    val recipientIds = rows.mapNotNull { it[Notifications.recipientUserId] }.distinct()
    val nickById = if (recipientIds.isEmpty()) {
        emptyMap()
    } else {
        Users.selectAll().where { Users.id inList recipientIds }
            .associate { it[Users.id] to it[Users.nickname] }
    }
    rows.map { row ->
        val (title, body) = parseAdminPayload(row[Notifications.payloadJson])
        val rid = row[Notifications.recipientUserId]
        AdminNotificationHistoryRow(
            id = row[Notifications.id],
            broadcastId = row[Notifications.broadcastId],
            recipientUserId = rid,
            recipientNickname = rid?.let { nickById[it] },
            title = title,
            body = body,
            read = row[Notifications.readAt] != null,
            createdAt = row[Notifications.createdAt]?.toString(),
        )
    }
}

fun adminDeleteNotification(notificationId: Long): Boolean = transaction {
    Notifications.deleteWhere {
        (Notifications.id eq notificationId) and (Notifications.type eq NOTIFICATION_TYPE_ADMIN_MESSAGE)
    } > 0
}

fun adminDeleteNotificationBroadcast(broadcastId: String): Int = transaction {
    Notifications.deleteWhere {
        (Notifications.broadcastId eq broadcastId) and (Notifications.type eq NOTIFICATION_TYPE_ADMIN_MESSAGE)
    }
}

fun adminSendNotifications(
    title: String,
    body: String,
    recipientUserIds: List<Long>?,
    broadcast: Boolean,
    attachment: AdminNotificationAttachment = AdminNotificationAttachment(),
): Int {
    val resolved = adminResolveNotificationRecipients(recipientUserIds, broadcast)
    return adminSendNotificationsToRecipients(title, body, resolved.valid, attachment).sent
}

fun persistAdminNotificationImage(pngBytes: ByteArray): String {
    val name = "${java.util.UUID.randomUUID()}.png"
    val relativeKey = "notifications/images/$name"
    val dest = File(fileStorageRoot(), relativeKey)
    dest.parentFile?.mkdirs()
    dest.writeBytes(pngBytes)
    return "/notifications/images/$name"
}

fun adminReplaceUserAvatar(userId: Long, pngBytes: ByteArray): Boolean = transaction {
    val row = Users.selectAll().where { Users.id eq userId }.singleOrNull() ?: return@transaction false
    val storageRoot = fileStorageRoot()
    val relativeKey = "avatars/$userId.png"
    val oldKey = row[Users.avatarStorageKey]
    val dest = File(storageRoot, relativeKey)
    dest.parentFile?.mkdirs()
    dest.writeBytes(pngBytes)
    if (!oldKey.isNullOrBlank() && oldKey != relativeKey) {
        File(storageRoot, oldKey).takeIf { it.isFile }?.delete()
    }
    Users.update({ Users.id eq userId }) {
        it[Users.avatarStorageKey] = relativeKey
        it[Users.updatedAt] = OffsetDateTime.now()
    }
    true
}



fun deleteAvatarFile(avatarStorageKey: String?) {

    if (avatarStorageKey.isNullOrBlank()) return

    try {

        val f = File(fileStorageRoot(), avatarStorageKey)

        if (f.isFile) f.delete()

    } catch (_: Exception) {

    }

}

