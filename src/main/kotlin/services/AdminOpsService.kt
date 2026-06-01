package com.example.services

import com.example.config.androidReleasesDirectory
import com.example.config.getenv
import com.example.database.Notifications
import com.example.database.Tracks
import com.example.database.Users
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import com.example.features.appupdate.AndroidReleaseManifest
import com.example.features.appupdate.AndroidReleaseService
import io.ktor.server.application.Application
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import java.lang.management.ManagementFactory
import java.time.Instant

private val opsJson = Json { ignoreUnknownKeys = true; prettyPrint = true }

fun dotEnvFile(): File = File(System.getProperty("user.dir"), ".env")

fun readDotEnvText(): String {
    val f = dotEnvFile()
    if (!f.isFile) return ""
    return f.readText()
}

fun writeDotEnvText(content: String) {
    dotEnvFile().writeText(content)
}

fun readAndroidManifestText(): String {
    val f = File(androidReleasesDirectory(), "manifest.json")
    if (!f.isFile) return opsJson.encodeToString(
        AndroidReleaseManifest(
            versionName = "1.0.0",
            versionCode = 1,
            apkFileName = "latest.apk",
            releaseNotes = "",
            mandatory = false,
        ),
    )
    return f.readText()
}

fun writeAndroidManifestText(content: String, application: Application) {
    opsJson.decodeFromString(AndroidReleaseManifest.serializer(), content)
    val dest = File(androidReleasesDirectory(), "manifest.json")
    dest.parentFile?.mkdirs()
    dest.writeText(content)
    AndroidReleaseService.refresh(application)
}

fun saveAndroidApk(bytes: ByteArray, fileName: String?, application: Application): String {
    val manifest = AndroidReleaseService.snapshot()?.manifest
    val name = fileName?.trim()?.takeIf { it.isNotEmpty() }
        ?: manifest?.apkFileName
        ?: "latest.apk"
    val dest = File(androidReleasesDirectory(), name)
    dest.parentFile?.mkdirs()
    dest.writeBytes(bytes)
    AndroidReleaseService.refresh(application)
    return name
}

data class AdminServerStatus(
    val startedAt: String,
    val uptimeSec: Long,
    val heapUsedMb: Long,
    val heapMaxMb: Long,
    val dbOk: Boolean,
    val dbError: String?,
    val usersCount: Long,
    val tracksCount: Long,
    val adminNotificationsCount: Long,
    val otaVersionName: String?,
    val otaVersionCode: Int?,
    val otaApkReady: Boolean,
    val musicStoragePath: String,
    val fileStoragePath: String,
)

@Volatile
var serverStartedAt: Instant = Instant.now()

fun buildServerStatus(): AdminServerStatus {
    val rt = Runtime.getRuntime()
    val heapUsed = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024)
    val heapMax = rt.maxMemory() / (1024 * 1024)
    val uptimeSec = ManagementFactory.getRuntimeMXBean().uptime / 1000
    var dbOk = false
    var dbErr: String? = null
    var users = 0L
    var tracks = 0L
    var adminNotif = 0L
    try {
        transaction {
            users = Users.selectAll().count()
            tracks = Tracks.selectAll().count()
            adminNotif = Notifications.selectAll()
                .where { Notifications.type eq NOTIFICATION_TYPE_ADMIN_MESSAGE }
                .count()
        }
        dbOk = true
    } catch (e: Exception) {
        dbErr = e.message
    }
    val ota = AndroidReleaseService.snapshot()
    return AdminServerStatus(
        startedAt = serverStartedAt.toString(),
        uptimeSec = uptimeSec,
        heapUsedMb = heapUsed,
        heapMaxMb = heapMax,
        dbOk = dbOk,
        dbError = dbErr,
        usersCount = users,
        tracksCount = tracks,
        adminNotificationsCount = adminNotif,
        otaVersionName = ota?.manifest?.versionName,
        otaVersionCode = ota?.manifest?.versionCode,
        otaApkReady = ota?.apkReady == true,
        musicStoragePath = getenv("MUSIC_STORAGE_DIR") ?: "music_storage",
        fileStoragePath = getenv("FILE_STORAGE_ROOT") ?: "file_storage",
    )
}
