package com.example.database

import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

/** Колонки для очереди модерации треков после удаления автора. */
fun ensureTracksModerationColumns() {
    transaction {
        exec(
            """
            ALTER TABLE tracks
            ADD COLUMN IF NOT EXISTS moderation_pending BOOLEAN NOT NULL DEFAULT FALSE
            """.trimIndent(),
        )
        exec(
            """
            ALTER TABLE tracks
            ADD COLUMN IF NOT EXISTS previous_uploader_label TEXT
            """.trimIndent(),
        )
        SchemaUtils.createMissingTablesAndColumns(Tracks)
    }
}
