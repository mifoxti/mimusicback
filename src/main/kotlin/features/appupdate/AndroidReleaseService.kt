package com.example.features.appupdate

import com.example.config.androidReleasesDirectory
import com.example.utils.sha256HexFile
import io.ktor.server.application.*
import kotlinx.serialization.json.Json
import java.io.File

private val releaseManifestJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * Кэш манифеста и SHA-256 APK. Пересчитывается при старте сервера
 * и при замене APK (по [File.lastModified]).
 */
object AndroidReleaseService {
    data class Snapshot(
        val manifest: AndroidReleaseManifest,
        val apkSha256: String,
        val apkReady: Boolean,
    )

    private data class Cached(
        val manifest: AndroidReleaseManifest,
        val apkSha256: String,
        val apkLastModified: Long,
        val apkFile: File,
    )

    @Volatile
    private var cached: Cached? = null

    fun refresh(application: Application) {
        reload()
        val snap = snapshot()
        when {
            snap == null ->
                application.log.info("Android OTA: manifest.json not found or invalid")
            !snap.apkReady ->
                application.log.info(
                    "Android OTA: v${snap.manifest.versionCode} (${snap.manifest.versionName}), APK not ready",
                )
            else ->
                application.log.info(
                    "Android OTA: v${snap.manifest.versionCode} (${snap.manifest.versionName}), sha256=${snap.apkSha256}",
                )
        }
    }

    fun snapshot(): Snapshot? {
        ensureApkHashFresh()
        val c = cached ?: return null
        val apkReady = c.apkFile.isFile && c.apkFile.length() > 0L
        return Snapshot(
            manifest = c.manifest,
            apkSha256 = if (apkReady) c.apkSha256 else "",
            apkReady = apkReady,
        )
    }

    private fun ensureApkHashFresh() {
        val c = cached ?: return
        val apk = c.apkFile
        if (apk.isFile && apk.lastModified() != c.apkLastModified) {
            reload()
        }
    }

    private fun reload() {
        val manifest = readManifest() ?: run {
            cached = null
            return
        }
        val apk = File(androidReleasesDirectory(), manifest.apkFileName)
        if (!apk.isFile || apk.length() == 0L) {
            cached = Cached(
                manifest = manifest,
                apkSha256 = "",
                apkLastModified = apk.lastModified(),
                apkFile = apk,
            )
            return
        }
        cached = Cached(
            manifest = manifest,
            apkSha256 = sha256HexFile(apk),
            apkLastModified = apk.lastModified(),
            apkFile = apk,
        )
    }

    private fun readManifest(): AndroidReleaseManifest? {
        val manifestFile = File(androidReleasesDirectory(), "manifest.json")
        if (!manifestFile.isFile) return null
        return try {
            releaseManifestJson.decodeFromString(
                AndroidReleaseManifest.serializer(),
                manifestFile.readText(),
            )
        } catch (_: Exception) {
            null
        }
    }
}
