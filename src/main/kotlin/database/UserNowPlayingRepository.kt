package com.example.database

import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

/** Один ряд на пользователя; безопасно при параллельных PUT /me/now-playing. */
fun upsertUserNowPlaying(userId: Long, trackId: Long) {
    val now = OffsetDateTime.now()
    val updated = UserNowPlaying.update({ UserNowPlaying.userId eq userId }) {
        it[UserNowPlaying.trackId] = trackId
        it[UserNowPlaying.updatedAt] = now
    }
    if (updated > 0) return
    try {
        UserNowPlaying.insert {
            it[UserNowPlaying.userId] = userId
            it[UserNowPlaying.trackId] = trackId
            it[UserNowPlaying.updatedAt] = now
        }
    } catch (_: ExposedSQLException) {
        UserNowPlaying.update({ UserNowPlaying.userId eq userId }) {
            it[UserNowPlaying.trackId] = trackId
            it[UserNowPlaying.updatedAt] = now
        }
    }
}

fun clearUserNowPlaying(userId: Long) {
    UserNowPlaying.deleteWhere { UserNowPlaying.userId eq userId }
}
