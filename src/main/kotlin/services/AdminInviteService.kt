package com.example.services

import com.example.database.InviteKeys
import com.example.database.Users
import com.example.database.ensureBootstrapTestInviteKey
import com.example.utils.generateInviteKeyBody
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.SqlExpressionBuilder.inList
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

data class AdminInviteKeyRow(
    val id: Long,
    val keyCode: String,
    val issuedByUserId: Long?,
    val issuedByNickname: String?,
    val issuedByAvatarUrl: String?,
    val createdAt: String?,
    val revokedAt: String?,
    val redeemedAt: String?,
    val redeemedByUserId: Long?,
    val redeemedByNickname: String?,
    val notes: String?,
)

fun ensureInviteKeyHolderReady() {
    ensureBootstrapTestInviteKey()
}

private fun inviteKeyHolderUserId(): Long = transaction {
    Users.selectAll()
        .where { Users.nickname eq "__invite_key_holder__" }
        .singleOrNull()
        ?.get(Users.id)
        ?: error("Invite key holder user missing; restart server")
}

fun adminListInviteKeys(limit: Int, includeRevoked: Boolean): List<AdminInviteKeyRow> = transaction {
    val query = InviteKeys.selectAll().orderBy(InviteKeys.id to SortOrder.DESC)
    val rows = (if (includeRevoked) query else query.where { InviteKeys.revokedAt.isNull() }).limit(limit)
    val issuerIds = rows.mapNotNull { row ->
        row[InviteKeys.issuedByUserId] ?: row[InviteKeys.creatorUserId]
    }.distinct()
    val redeemerIds = rows.mapNotNull { it[InviteKeys.redeemedByUserId] }.distinct()
    val userIds = (issuerIds + redeemerIds).distinct()
    val usersById = if (userIds.isEmpty()) {
        emptyMap()
    } else {
        Users.selectAll().where { Users.id inList userIds }
            .associate { it[Users.id] to it }
    }
    rows.map { row ->
        val issuerId = row[InviteKeys.issuedByUserId] ?: row[InviteKeys.creatorUserId]
        val u = usersById[issuerId]
        val redeemerId = row[InviteKeys.redeemedByUserId]
        val redeemer = redeemerId?.let { usersById[it] }
        AdminInviteKeyRow(
            id = row[InviteKeys.id],
            keyCode = row[InviteKeys.keyCode],
            issuedByUserId = issuerId,
            issuedByNickname = u?.get(Users.nickname),
            issuedByAvatarUrl = issuerId?.let { "/users/$it/avatar" },
            createdAt = row[InviteKeys.createdAt]?.toString(),
            revokedAt = row[InviteKeys.revokedAt]?.toString(),
            redeemedAt = row[InviteKeys.redeemedAt]?.toString(),
            redeemedByUserId = redeemerId,
            redeemedByNickname = redeemer?.get(Users.nickname),
            notes = row[InviteKeys.notes],
        )
    }
}

fun adminGenerateInviteKeys(count: Int, issuedByUserId: Long): List<String> = transaction {
    val capped = count.coerceIn(1, 100)
    if (Users.selectAll().where { Users.id eq issuedByUserId }.none()) {
        return@transaction emptyList()
    }
    val holderId = inviteKeyHolderUserId()
    val now = OffsetDateTime.now()
    val created = mutableListOf<String>()
    repeat(capped) {
        var code: String? = null
        repeat(24) {
            if (code != null) return@repeat
            val candidate = generateInviteKeyBody()
            if (InviteKeys.selectAll().where { InviteKeys.keyCode eq candidate }.none()) {
                code = candidate
            }
        }
        val key = code ?: return@repeat
        InviteKeys.insert {
            it[InviteKeys.keyCode] = key
            it[InviteKeys.creatorUserId] = holderId
            it[InviteKeys.issuedByUserId] = issuedByUserId
            it[InviteKeys.createdAt] = now
            it[InviteKeys.revokedAt] = null
            it[InviteKeys.notes] = "Admin batch"
        }
        created.add(key)
    }
    created
}

fun adminRevokeInviteKey(keyId: Long): Boolean = transaction {
    val updated = InviteKeys.update({ InviteKeys.id eq keyId }) {
        it[InviteKeys.revokedAt] = OffsetDateTime.now()
    }
    updated > 0
}
