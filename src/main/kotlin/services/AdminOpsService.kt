package com.example.services

import com.example.config.androidReleasesDirectory
import com.example.config.getenv
import com.example.database.Notifications
import com.example.database.Tracks
import com.example.database.Users
import com.example.database.UserPresence
import com.example.colisten.ColistenRoomManager
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.greaterEq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.selectAll
import com.example.features.appupdate.AndroidReleaseManifest
import com.example.features.appupdate.AndroidReleaseService
import io.ktor.server.application.Application
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File
import java.lang.management.ManagementFactory
import java.time.Instant
import java.time.OffsetDateTime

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

/** Безопасное имя APK для диска (без путей и `..`). */
fun sanitizeApkFileName(raw: String?): String {
    val base = raw
        ?.trim()
        ?.substringAfterLast('/')
        ?.substringAfterLast('\\')
        ?.trim()
        .orEmpty()
    val manifestName = AndroidReleaseService.snapshot()?.manifest?.apkFileName?.trim()
    val name = base.takeIf { it.isNotEmpty() }
        ?: manifestName?.takeIf { it.isNotEmpty() }
        ?: "latest.apk"
    if (name.contains("..") || name.contains('/') || name.contains('\\')) {
        throw IllegalArgumentException("Недопустимое имя файла")
    }
    if (!name.endsWith(".apk", ignoreCase = true)) {
        throw IllegalArgumentException("Нужен файл с расширением .apk")
    }
    if (!name.matches(Regex("^[A-Za-z0-9._-]+\\.apk$", RegexOption.IGNORE_CASE))) {
        throw IllegalArgumentException("Имя APK: только латиница, цифры, точка, дефис, подчёркивание")
    }
    return name
}

/** После записи во временный файл — переименовать в финальный и обновить OTA-кэш. */
fun finalizeAndroidApkUpload(tempFile: File, apkFileName: String, application: Application): Pair<String, Long> {
    val name = sanitizeApkFileName(apkFileName)
    val destDir = androidReleasesDirectory()
    destDir.mkdirs()
    val dest = File(destDir, name)
    if (!tempFile.isFile || tempFile.length() <= 0L) {
        throw IllegalArgumentException("Пустой или отсутствующий загруженный файл")
    }
    if (dest.absolutePath != tempFile.absolutePath) {
        dest.parentFile?.mkdirs()
        if (dest.exists() && !dest.delete()) {
            throw IllegalStateException("Не удалось заменить существующий APK (файл занят?)")
        }
        if (!tempFile.renameTo(dest)) {
            tempFile.copyTo(dest, overwrite = true)
            tempFile.delete()
        }
    }
    AndroidReleaseService.refresh(application)
    return name to dest.length()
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

data class AdminLiveUser(val id: Long, val nickname: String, val lastSeenAt: String, val roomId: String?)
data class AdminLiveRoom(
    val roomId: String,
    val ownerId: Int,
    val ownerNickname: String,
    val participants: List<String>,
    val trackId: Int?,
    val trackKey: String?,
    val queueSize: Int,
    val playing: Boolean,
    val hostRecovering: Boolean,
    val stateVersion: Long,
)
data class AdminLiveStatus(val onlineUsers: List<AdminLiveUser>, val rooms: List<AdminLiveRoom>)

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

fun buildAdminLiveStatus(): AdminLiveStatus {
    val rooms = ColistenRoomManager.listRoomStates()
    val roomByUser = rooms.flatMap { state -> state.participantIds.map { it to state.roomId } }.toMap()
    val names = transaction {
        val ids = rooms.flatMap { listOf(it.ownerId) + it.participantIds }.distinct()
        if (ids.isEmpty()) emptyMap() else Users.selectAll().where { Users.id inList ids.map(Int::toLong) }
            .associate { it[Users.id].toInt() to it[Users.nickname] }
    }
    val online = transaction {
        val threshold = OffsetDateTime.now().minusSeconds(20)
        UserPresence.selectAll().where { UserPresence.lastSeenAt greaterEq threshold }
            .mapNotNull { presence ->
                val id = presence[UserPresence.userId]
                val user = Users.selectAll().where { Users.id eq id }.singleOrNull() ?: return@mapNotNull null
                AdminLiveUser(id, user[Users.nickname], presence[UserPresence.lastSeenAt].toString(), roomByUser[id.toInt()])
            }
            .sortedBy { it.nickname.lowercase() }
    }
    return AdminLiveStatus(
        onlineUsers = online,
        rooms = rooms.map { state ->
            AdminLiveRoom(
                roomId = state.roomId,
                ownerId = state.ownerId,
                ownerNickname = names[state.ownerId] ?: "#${state.ownerId}",
                participants = state.participantIds.map { id -> names[id] ?: "#$id" },
                trackId = state.trackId,
                trackKey = state.trackKey,
                queueSize = maxOf(state.queueTrackIds.size, state.queueTrackKeys.size),
                playing = state.playing,
                hostRecovering = state.hostRecovering,
                stateVersion = state.stateVersion,
            )
        },
    )
}
