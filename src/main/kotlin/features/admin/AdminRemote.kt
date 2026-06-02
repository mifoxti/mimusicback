package com.example.features.admin



import kotlinx.serialization.Serializable



@Serializable

data class AdminLoginReceive(

    val password: String = "",

)



@Serializable

data class AdminOkRemote(

    val ok: Boolean = true,

)



@Serializable

data class AdminTrackRowRemote(

    val id: Long,

    val title: String,

    val artists: List<String> = emptyList(),

    val artist: String? = null,

    val uploaderUserId: Long,

    val uploaderNickname: String?,

    val coverUrl: String,

    val moderationPending: Boolean = false,

    val previousUploaderLabel: String? = null,

)



@Serializable

data class AdminUserRowRemote(

    val id: Long,

    val nickname: String,

    val email: String?,

    val isAdmin: Boolean,

    val avatarUrl: String,

)



@Serializable

data class AdminUserSearchRowRemote(

    val id: Long,

    val nickname: String,

)



@Serializable

data class AdminTrackPatchReceive(

    val title: String? = null,

    val artist: String? = null,

    val artists: List<String>? = null,

    val uploaderUserId: Long? = null,

    val clearModeration: Boolean? = null,

)



@Serializable

data class AdminUserPatchReceive(

    val nickname: String? = null,

    val bio: String? = null,

    val isAdmin: Boolean? = null,

)



@Serializable

data class AdminThoughtRowRemote(

    val id: Long,

    val authorUserId: Long,

    val authorNickname: String?,

    val bodyText: String?,

    val attachmentType: Int?,

    val attachmentTrackId: Long?,

    val attachmentPlaylistId: Long?,

    val createdAt: String?,

)



@Serializable

data class AdminThoughtPatchReceive(

    val bodyText: String? = null,

    val attachmentType: Int? = null,

    val attachmentTrackId: Long? = null,

    val attachmentPlaylistId: Long? = null,

)



@Serializable

data class AdminNotificationSendReceive(

    val title: String = "",

    val body: String = "",

    val recipientUserId: Long? = null,

    val recipientUserIds: List<Long>? = null,

    val broadcast: Boolean = false,

    val imageUrl: String? = null,

    val trackId: Long? = null,

    val playlistId: Long? = null,

)



@Serializable

data class AdminNotificationSendRemote(

    val sent: Int,

    val async: Boolean = false,

    val broadcastId: String? = null,

    val invalidRecipientIds: List<Long> = emptyList(),

    val failedUserIds: List<Long> = emptyList(),

    val requestedCount: Int = 0,

)



@Serializable

data class AdminNotificationHistoryRowRemote(

    val id: Long,

    val broadcastId: String?,

    val recipientUserId: Long?,

    val recipientNickname: String?,

    val title: String,

    val body: String,

    val read: Boolean,

    val createdAt: String?,

)



@Serializable

data class AdminNotificationBatchDeleteRemote(

    val deleted: Int,

)



@Serializable

data class AdminNotificationImageRemote(

    val imageUrl: String,

)



@Serializable

data class AdminInviteKeyRowRemote(

    val id: Long,

    val keyCode: String,

    val issuedByUserId: Long?,

    val issuedByNickname: String?,

    val issuedByAvatarUrl: String?,

    val createdAt: String?,

    val revokedAt: String?,

    val redeemedAt: String? = null,

    val redeemedByUserId: Long? = null,

    val redeemedByNickname: String? = null,

    val notes: String?,

)



@Serializable

data class AdminInviteGenerateReceive(

    val count: Int = 1,

    val issuedByUserId: Long? = null,

)



@Serializable

data class AdminInviteGenerateRemote(

    val keys: List<String>,

)



@Serializable

data class AdminDeleteUserRemote(

    val tracksSentToModeration: Int = 0,

)



@Serializable

data class AdminTrackUploadRemote(

    val trackId: Int,

    val status: String = "ok",

    val title: String = "",

    val artist: String? = null,

    val coverUrl: String = "",

)



@Serializable

data class AdminTrackProbeRemote(

    val title: String? = null,

    val artist: String? = null,

    val coverBase64: String? = null,

)

