package com.example.features.appupdate

import com.example.config.androidReleasesDirectory
import com.example.utils.sha256HexFile
import io.ktor.server.application.Application
import io.ktor.server.application.log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import java.io.File

private val releaseManifestJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * Кэш манифеста и SHA-256 APK. Хеш пересчитывается в фоне после замены APK,
 * чтобы загрузка через админку не держала ~90MB в heap и не блокировала HTTP.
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

    @Volatile
    private var hashJob: Job? = null

    private val cacheLock = Any()

    fun refresh(application: Application) {
        reloadLight()
        scheduleApkHashRecompute(application)
        logSnapshot(application)
    }

    fun snapshot(): Snapshot? {
        val c = cached ?: return null
        val apk = c.apkFile
        if (apk.isFile && apk.lastModified() != c.apkLastModified) {
            reloadLight()
            return snapshot()
        }
        val current = cached ?: return null
        val apkReady = current.apkFile.isFile && current.apkFile.length() > 0L
        return Snapshot(
            manifest = current.manifest,
            apkSha256 = if (apkReady) current.apkSha256 else "",
            apkReady = apkReady,
        )
    }

    private fun reloadLight() {
        val manifest = readManifest() ?: run {
            synchronized(cacheLock) { cached = null }
            return
        }
        val apk = File(androidReleasesDirectory(), manifest.apkFileName)
        val mtime = if (apk.isFile) apk.lastModified() else 0L
        val ready = apk.isFile && apk.length() > 0L
        synchronized(cacheLock) {
            val prev = cached
            val reuseHash = ready &&
                prev != null &&
                prev.apkFile.absolutePath == apk.absolutePath &&
                prev.apkLastModified == mtime &&
                prev.apkSha256.isNotEmpty()
            cached = Cached(
                manifest = manifest,
                apkSha256 = if (reuseHash) prev!!.apkSha256 else "",
                apkLastModified = mtime,
                apkFile = apk,
            )
        }
    }

    private fun scheduleApkHashRecompute(application: Application) {
        val apk = synchronized(cacheLock) { cached?.apkFile } ?: return
        if (!apk.isFile || apk.length() == 0L) return
        if (synchronized(cacheLock) { cached?.apkSha256?.isNotEmpty() == true }) return

        hashJob?.cancel()
        hashJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val hash = sha256HexFile(apk)
                val mtime = apk.lastModified()
                synchronized(cacheLock) {
                    val c = cached ?: return@synchronized
                    if (c.apkFile.absolutePath != apk.absolutePath) return@synchronized
                    if (c.apkLastModified != mtime) return@synchronized
                    cached = c.copy(apkSha256 = hash)
                }
                application.log.info(
                    "Android OTA: sha256 recomputed for ${apk.name} ($hash)",
                )
            } catch (e: Exception) {
                application.log.warn("Android OTA: sha256 recompute failed: ${e.message}")
            }
        }
    }

    private fun logSnapshot(application: Application) {
        val snap = snapshot()
        when {
            snap == null ->
                application.log.info("Android OTA: manifest.json not found or invalid")
            !snap.apkReady ->
                application.log.info(
                    "Android OTA: v${snap.manifest.versionCode} (${snap.manifest.versionName}), APK not ready",
                )
            snap.apkSha256.isEmpty() ->
                application.log.info(
                    "Android OTA: v${snap.manifest.versionCode} (${snap.manifest.versionName}), APK ready, sha256 pending",
                )
            else ->
                application.log.info(
                    "Android OTA: v${snap.manifest.versionCode} (${snap.manifest.versionName}), sha256=${snap.apkSha256}",
                )
        }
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
