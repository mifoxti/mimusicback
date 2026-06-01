package com.example.features.admin

import com.example.config.uploadMaxBytes
import com.example.features.upload.receiveMultipartSingleFile
import com.example.services.buildServerStatus
import com.example.services.readAndroidManifestText
import com.example.services.readDotEnvText
import com.example.services.saveAndroidApk
import com.example.services.writeAndroidManifestText
import com.example.services.writeDotEnvText
import com.example.services.dotEnvFile
import com.example.utils.requireAdmin
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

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
                val maxBytes = uploadMaxBytes().coerceAtLeast(50 * 1024 * 1024)
                val read = call.receiveMultipartSingleFile(maxBytes)
                if (read.tooLargeMessage != null) {
                    call.respond(HttpStatusCode.PayloadTooLarge, read.tooLargeMessage!!)
                    return@post
                }
                val bytes = read.bytes ?: run {
                    call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Expected APK file"))
                    return@post
                }
                val fileName = call.request.queryParameters["fileName"]
                val saved = saveAndroidApk(bytes, fileName, application)
                call.respond(AdminApkUploadRemote(fileName = saved, sizeBytes = bytes.size.toLong()))
            }
        }
    }
}
