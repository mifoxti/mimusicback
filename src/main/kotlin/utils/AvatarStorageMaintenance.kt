package com.example.utils

import com.example.database.Users
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import java.io.File

/**
 * Удаляет файлы в `avatars/`, на которые нет ссылки в [Users.avatarStorageKey].
 * Один пользователь = один файл `avatars/{id}.png`; старые копии с другими именами не нужны.
 */
fun purgeUnreferencedAvatarFiles(storageRoot: File) {
    val avatarsDir = File(storageRoot, "avatars")
    if (!avatarsDir.isDirectory) return

    val referenced = transaction {
        Users.selectAll()
            .mapNotNull { it[Users.avatarStorageKey]?.trim()?.takeIf { k -> k.isNotEmpty() } }
            .toSet()
    }

    avatarsDir.listFiles()?.forEach { file ->
        if (!file.isFile) return@forEach
        val key = "avatars/${file.name}"
        if (key !in referenced) {
            file.delete()
        }
    }
}

/** Удаляет лишние файлы того же пользователя (legacy-имена), кроме канонического [canonicalFile]. */
fun deleteLegacyAvatarFilesForUser(storageRoot: File, userId: Long, canonicalFile: File) {
    val avatarsDir = File(storageRoot, "avatars")
    if (!avatarsDir.isDirectory) return
    val canonicalPath = canonicalFile.canonicalFile.absolutePath
    val prefix = "$userId."
    avatarsDir.listFiles()?.forEach { file ->
        if (!file.isFile) return@forEach
        if (file.name.startsWith(prefix) && file.canonicalFile.absolutePath != canonicalPath) {
            file.delete()
        }
    }
}
