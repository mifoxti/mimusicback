package com.example.database

import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

/**
 * Порядок лайков в «Любимых»: монотонный [TrackLikes.id] (порядок INSERT).
 * На существующих БД добавляет колонку; новые строки получают id автоматически.
 */
fun ensureTrackLikesInsertOrder() {
    transaction {
        exec(
            """
            ALTER TABLE track_likes
            ADD COLUMN IF NOT EXISTS id BIGSERIAL
            """.trimIndent(),
        )
        SchemaUtils.createMissingTablesAndColumns(TrackLikes)
    }
}
