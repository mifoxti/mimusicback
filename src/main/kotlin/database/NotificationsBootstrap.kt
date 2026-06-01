package com.example.database

import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

fun ensureNotificationsBroadcastColumn() {
    transaction {
        exec(
            """
            ALTER TABLE notifications
            ADD COLUMN IF NOT EXISTS broadcast_id text
            """.trimIndent(),
        )
        SchemaUtils.createMissingTablesAndColumns(Notifications)
    }
}
