package com.example.features.appupdate

import kotlinx.serialization.Serializable

@Serializable
data class AndroidReleaseManifest(
    val versionName: String,
    val versionCode: Int,
    val apkFileName: String = "latest.apk",
    val releaseNotes: String = "",
    val mandatory: Boolean = false,
    val minVersionCode: Int? = null,
)

@Serializable
data class AndroidUpdateCheckRemote(
    val updateAvailable: Boolean,
    val latestVersionCode: Int,
    val latestVersionName: String,
    val downloadUrl: String,
    val sha256: String,
    val releaseNotes: String,
    val mandatory: Boolean = false,
)
