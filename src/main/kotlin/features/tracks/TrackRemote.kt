package com.example.features.tracks

import kotlinx.serialization.Serializable

@Serializable
data class TrackRemote(
    val id: Int,
    val title: String,
    val artist: String?,
    val duration: Int?,
    val cover: String?,
    val genres: List<String> = emptyList(),
    val playCount: Int? = null,
    val uploaderUserId: Int? = null,
    val uploaderNickname: String? = null,
)

@Serializable
data class RecentUploaderRemote(
    val userId: Int,
    val nickname: String,
)