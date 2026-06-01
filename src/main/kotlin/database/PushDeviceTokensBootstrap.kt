package com.example.database

import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

fun ensurePushDeviceTokensTable() {
    transaction {
        SchemaUtils.createMissingTablesAndColumns(PushDeviceTokens)
        exec(
            """
            CREATE UNIQUE INDEX IF NOT EXISTS push_device_tokens_token_uidx
            ON push_device_tokens (token)
            """.trimIndent(),
        )
    }
}
