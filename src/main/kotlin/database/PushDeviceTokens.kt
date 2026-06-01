package com.example.database

import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.javatime.timestampWithTimeZone

object PushDeviceTokens : Table("push_device_tokens") {
    val id = long("id").autoIncrement()
    val userId = long("user_id")
    val token = text("token")
    val platform = varchar("platform", 16)
    val updatedAt = timestampWithTimeZone("updated_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
