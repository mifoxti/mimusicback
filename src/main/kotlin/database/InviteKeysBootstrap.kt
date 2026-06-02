package com.example.database

import org.jetbrains.exposed.sql.SchemaUtils
import org.jetbrains.exposed.sql.transactions.transaction

fun ensureInviteKeysAdminColumns() {
    transaction {
        exec(
            """
            ALTER TABLE invite_keys
            ADD COLUMN IF NOT EXISTS issued_by_user_id bigint
            """.trimIndent(),
        )
        exec(
            """
            UPDATE invite_keys
            SET issued_by_user_id = creator_user_id
            WHERE issued_by_user_id IS NULL
            """.trimIndent(),
        )
        exec(
            """
            ALTER TABLE invite_keys
            DROP CONSTRAINT IF EXISTS unique_creator_user_id
            """.trimIndent(),
        )
        exec(
            """
            ALTER TABLE invite_keys
            ADD COLUMN IF NOT EXISTS redeemed_at timestamp with time zone
            """.trimIndent(),
        )
        exec(
            """
            ALTER TABLE invite_keys
            ADD COLUMN IF NOT EXISTS redeemed_by_user_id bigint
            """.trimIndent(),
        )
        SchemaUtils.createMissingTablesAndColumns(InviteKeys)
    }
}
