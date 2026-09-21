package com.example.features.admin

import kotlinx.serialization.Serializable

@Serializable
data class AdminServerStatusRemote(
    val startedAt: String,
    val uptimeSec: Long,
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val dbOk: Boolean,
    val dbError: String? = null,
    val usersCount: Long,
    val tracksCount: Long,
    val adminNotificationsCount: Long,
    val otaVersionName: String? = null,
    val otaVersionCode: Int? = null,
    val otaApkReady: Boolean = false,
    val musicStoragePath: String,
    val fileStoragePath: String,
)

@Serializable
data class AdminLiveUserRemote(
    val id: Long,
    val nickname: String,
    val lastSeenAt: String,
    val roomId: String? = null,
)

@Serializable
data class AdminLiveRoomRemote(
    val roomId: String,
    val ownerId: Int,
    val ownerNickname: String,
    val participants: List<String>,
    val trackId: Int? = null,
    val trackKey: String? = null,
    val queueSize: Int,
    val playing: Boolean,
    val hostRecovering: Boolean,
    val stateVersion: Long,
)

@Serializable
data class AdminLiveStatusRemote(
    val onlineUsers: List<AdminLiveUserRemote>,
    val rooms: List<AdminLiveRoomRemote>,
)

@Serializable
data class AdminTextFileRemote(
    val path: String,
    val content: String,
)

@Serializable
data class AdminTextFilePutReceive(
    val content: String,
)

@Serializable
data class AdminApkUploadRemote(
    val fileName: String,
    val sizeBytes: Long,
)
