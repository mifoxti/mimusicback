package com.example.services

import com.example.config.musicStorageDirectory
import com.example.config.uploadMaxBytes
import com.example.database.Tracks
import com.example.database.Users
import com.example.utils.deleteTrackMediaFiles
import com.example.utils.extractEmbeddedCoverPngBytes
import com.example.utils.looksLikeSupportedAudioUpload
import com.example.utils.persistTrackCoverPng
import com.example.utils.SafeImage
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.io.File
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.UUID

sealed class AdminMediaReplaceResult {
    data object Missing : AdminMediaReplaceResult()
    data class Invalid(val message: String) : AdminMediaReplaceResult()
    data object Ok : AdminMediaReplaceResult()
}

fun adminReplaceTrackCover(trackId: Long, imageBytes: ByteArray, maxBytes: Int): AdminMediaReplaceResult {
    val png = try {
        SafeImage.rasterToLosslessPngBytes(imageBytes, maxBytes)
    } catch (e: Exception) {
        return AdminMediaReplaceResult.Invalid(e.message ?: "Некорректное изображение")
    }
    return transaction {
        val row = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
            ?: return@transaction AdminMediaReplaceResult.Missing
        val oldCover = row[Tracks.coverStorageKey]
        val coverKey = persistTrackCoverPng(trackId, png)
        Tracks.update({ Tracks.id eq trackId }) {
            it[Tracks.coverStorageKey] = coverKey
            it[Tracks.updatedAt] = OffsetDateTime.now()
        }
        if (!oldCover.isNullOrBlank() && oldCover != coverKey) {
            try {
                val f = java.io.File(com.example.config.fileStorageRoot(), oldCover)
                if (f.isFile) f.delete()
            } catch (_: Exception) {
            }
        }
        AdminMediaReplaceResult.Ok
    }
}

fun adminReplaceTrackAudio(trackId: Long, bytes: ByteArray, maxBytes: Int): AdminMediaReplaceResult {
    if (!looksLikeSupportedAudioUpload(bytes)) {
        return AdminMediaReplaceResult.Invalid("Файл не похож на MP3/WAV/M4A")
    }
    return transaction {
        val row = Tracks.selectAll().where { Tracks.id eq trackId }.singleOrNull()
            ?: return@transaction AdminMediaReplaceResult.Missing
        val uploaderId = row[Tracks.uploaderUserId]
        val oldAudioKey = row[Tracks.audioStorageKey]
        val oldCoverKey = row[Tracks.coverStorageKey]

        val musicRoot = musicStorageDirectory()
        val dir = File(musicRoot, "uploads/$uploaderId/admin").apply { mkdirs() }
        val work = File(dir, "_work").apply { mkdirs() }
        val inFile = File(work, "${UUID.randomUUID()}_in")
        inFile.writeBytes(bytes)
        val outName = "${UUID.randomUUID()}.m4a"
        val dest = File(dir, outName)

        val probeIn = AudioTranscodeService.probe(inFile)
        val transcodeErr = AudioTranscodeService.transcodeToM4aAac(inFile, dest)
        if (transcodeErr != null) {
            inFile.delete()
            dest.delete()
            return@transaction AdminMediaReplaceResult.Invalid("Конвертация: $transcodeErr")
        }
        val probeOut = AudioTranscodeService.probe(dest)
        val embeddedCover = extractEmbeddedCoverPngBytes(inFile, maxBytes)
        inFile.delete()

        val durationSec = probeOut.durationSec ?: probeIn.durationSec ?: 0.0
        val durationMs = (durationSec * 1000.0).toLong().coerceAtLeast(0L).toInt()
        val relativeKey = "uploads/$uploaderId/admin/$outName"
        val hash = sha256FileAdmin(dest)

        Tracks.update({ Tracks.id eq trackId }) {
            it[Tracks.audioStorageKey] = relativeKey
            it[Tracks.hash] = hash
            it[Tracks.durationMs] = durationMs
            it[Tracks.updatedAt] = OffsetDateTime.now()
        }

        if (embeddedCover != null && oldCoverKey.isNullOrBlank()) {
            val coverKey = persistTrackCoverPng(trackId, embeddedCover)
            Tracks.update({ Tracks.id eq trackId }) {
                it[Tracks.coverStorageKey] = coverKey
            }
        }

        deleteTrackMediaFiles(oldAudioKey, null)
        AdminMediaReplaceResult.Ok
    }
}

private fun sha256FileAdmin(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { stream ->
        val buffer = ByteArray(8192)
        var n: Int
        while (stream.read(buffer).also { n = it } != -1) {
            digest.update(buffer, 0, n)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

fun uploadMaxBytesForAdmin(): Int = uploadMaxBytes()
