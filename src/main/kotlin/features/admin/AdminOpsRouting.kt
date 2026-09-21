package com.example.features.admin

import com.example.config.uploadMaxBytes
import com.example.config.androidReleasesDirectory
import com.example.features.upload.receiveMultipartSingleFileToDisk
import com.example.services.buildServerStatus
import com.example.services.buildAdminLiveStatus
import com.example.services.readAndroidManifestText
import com.example.services.readDotEnvText
import com.example.services.finalizeAndroidApkUpload
import com.example.services.sanitizeApkFileName
import com.example.services.writeAndroidManifestText
import com.example.services.writeDotEnvText
import com.example.services.dotEnvFile
import com.example.utils.requireAdmin
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.io.File
import io.ktor.server.application.log

fun Application.configureAdminOpsRouting() {
    val application = this
    routing {
        route("/admin/api/ops") {
            get("/status") {
                if (!call.requireAdmin()) return@get
                val s = buildServerStatus()
                call.respond(
                    AdminServerStatusRemote(
                        startedAt = s.startedAt,
                        uptimeSec = s.uptimeSec,
                        heapUsedMb = s.heapUsedMb,
                        heapMaxMb = s.heapMaxMb,
                        dbOk = s.dbOk,
                        dbError = s.dbError,
                        usersCount = s.usersCount,
                        tracksCount = s.tracksCount,
                        adminNotificationsCount = s.adminNotificationsCount,
                        otaVersionName = s.otaVersionName,
                        otaVersionCode = s.otaVersionCode,
                        otaApkReady = s.otaApkReady,
                        musicStoragePath = s.musicStoragePath,
                        fileStoragePath = s.fileStoragePath,
                    ),
                )
            }

            get("/live") {
                if (!call.requireAdmin()) return@get
                val live = buildAdminLiveStatus()
                call.respond(
                    AdminLiveStatusRemote(
                        onlineUsers = live.onlineUsers.map {
                            AdminLiveUserRemote(it.id, it.nickname, it.lastSeenAt, it.roomId)
                        },
                        rooms = live.rooms.map {
                            AdminLiveRoomRemote(
                                roomId = it.roomId,
                                ownerId = it.ownerId,
                                ownerNickname = it.ownerNickname,
                                participants = it.participants,
                                trackId = it.trackId,
                                trackKey = it.trackKey,
                                queueSize = it.queueSize,
                                playing = it.playing,
                                hostRecovering = it.hostRecovering,
                                stateVersion = it.stateVersion,
                            )
                        },
                    ),
                )
            }

            get("/env") {
                if (!call.requireAdmin()) return@get
                call.respond(
                    AdminTextFileRemote(
                        path = dotEnvFile().absolutePath,
                        content = readDotEnvText(),
                    ),
                )
            }

            put("/env") {
                if (!call.requireAdmin()) return@put
                val body = try {
                    call.receive<AdminTextFilePutReceive>()
                } catch (_: Exception) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))
                    return@put
                }
                writeDotEnvText(body.content)
                call.respond(AdminOkRemote())
            }

            get("/manifest") {
                if (!call.requireAdmin()) return@get
                val dir = com.example.config.androidReleasesDirectory()
                call.respond(
                    AdminTextFileRemote(
                        path = "${dir.absolutePath}/manifest.json",
                        content = readAndroidManifestText(),
                    ),
                )
            }

            put("/manifest") {
                if (!call.requireAdmin()) return@put
                val body = try {
                    call.receive<AdminTextFilePutReceive>()
                } catch (_: Exception) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Invalid JSON"))
                    return@put
                }
                try {
                    writeAndroidManifestText(body.content, application)
                } catch (e: Exception) {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "Invalid manifest")))
                    return@put
                }
                call.respond(AdminOkRemote())
            }

            post("/apk") {
                if (!call.requireAdmin()) return@post
                // Долгая загрузка ~90MB: nginx должен иметь proxy_read_timeout 300s+ и client_max_body_size 100m
                val destDir = androidReleasesDirectory()
                destDir.mkdirs()
                var tmp: File? = null
                try {
                    val maxBytes = uploadMaxBytes().coerceAtLeast(100 * 1024 * 1024)
                    val apkName = sanitizeApkFileName(call.request.queryParameters["fileName"])
                    tmp = File(destDir, "$apkName.part")
                    tmp.delete()
                    val read = call.receiveMultipartSingleFileToDisk(maxBytes, tmp)
                    if (read.tooLargeMessage != null) {
                        call.respond(HttpStatusCode.PayloadTooLarge, mapOf("error" to read.tooLargeMessage))
                        return@post
                    }
                    if (read.bytesWritten <= 0L || tmp?.isFile != true) {
                        call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Ожидается поле file с APK"))
                        return@post
                    }
                    val (saved, sizeBytes) = finalizeAndroidApkUpload(tmp!!, apkName, application)
                    call.respond(AdminApkUploadRemote(fileName = saved, sizeBytes = sizeBytes))
                } catch (e: IllegalArgumentException) {
                    application.log.warn("Admin APK upload rejected: ${e.message}")
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to (e.message ?: "Неверный запрос")))
                } catch (e: Exception) {
                    application.log.error("Admin APK upload failed", e)
                    call.respond(
                        HttpStatusCode.InternalServerError,
                        mapOf("error" to (e.message ?: e.javaClass.simpleName ?: "Upload failed")),
                    )
                } finally {
                    tmp?.takeIf { it.name.endsWith(".part") && it.isFile }?.delete()
                }
            }
        }
    }
}
