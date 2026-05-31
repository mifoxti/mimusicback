package com.example.features.appupdate

import com.example.config.androidReleasesDirectory
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import java.io.File

fun Application.configureAppUpdateRouting() {
    routing {
        get("/app/update/android") {
            val clientVersionCode =
                call.request.queryParameters["versionCode"]?.toIntOrNull() ?: 0

            val release = AndroidReleaseService.snapshot() ?: run {
                call.respond(
                    AndroidUpdateCheckRemote(
                        updateAvailable = false,
                        latestVersionCode = clientVersionCode,
                        latestVersionName = call.request.queryParameters["versionName"].orEmpty(),
                        downloadUrl = "",
                        sha256 = "",
                        releaseNotes = "",
                        mandatory = false,
                    ),
                )
                return@get
            }

            val manifest = release.manifest
            val newerThanClient = manifest.versionCode > clientVersionCode
            val belowMin = manifest.minVersionCode?.let { clientVersionCode < it } == true
            val updateAvailable = release.apkReady && (newerThanClient || belowMin)
            val mandatory = manifest.mandatory || belowMin

            call.respond(
                AndroidUpdateCheckRemote(
                    updateAvailable = updateAvailable,
                    latestVersionCode = manifest.versionCode,
                    latestVersionName = manifest.versionName,
                    downloadUrl = if (release.apkReady) {
                        "/app/releases/android/${manifest.apkFileName}"
                    } else {
                        ""
                    },
                    sha256 = release.apkSha256,
                    releaseNotes = manifest.releaseNotes,
                    mandatory = mandatory,
                ),
            )
        }

        get("/app/releases/android/{file}") {
            val fileName = call.parameters["file"]?.trim().orEmpty()
            if (fileName.isBlank() || fileName.contains("..") || fileName.contains('/')) {
                call.respond(HttpStatusCode.BadRequest)
                return@get
            }
            val file = File(androidReleasesDirectory(), fileName)
            if (!file.isFile) {
                call.respond(HttpStatusCode.NotFound)
                return@get
            }
            call.respond(LocalFileContent(file, ContentType.Application.OctetStream))
        }
    }
}
