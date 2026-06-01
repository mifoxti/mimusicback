package com.example.utils

import com.example.config.getenv
import com.example.database.AuthSessions
import com.example.database.Users
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction

const val ADMIN_KEY_HEADER = "X-Admin-Key"

suspend fun ApplicationCall.requireAdmin(): Boolean {
    if (adminKeyValid()) return true
    if (adminUserFromBearer()) return true
    respond(HttpStatusCode.Unauthorized, mapOf("error" to "Admin access required"))
    return false
}

private fun ApplicationCall.adminKeyValid(): Boolean {
    val expected = getenv("ADMIN_PANEL_PASSWORD")?.trim().orEmpty()
    if (expected.isEmpty()) return false
    val provided = request.headers[ADMIN_KEY_HEADER]?.trim().orEmpty()
    return provided.isNotEmpty() && provided == expected
}

private suspend fun ApplicationCall.adminUserFromBearer(): Boolean {
    val uid = currentUserId()?.toLong() ?: return false
    return newSuspendedTransaction {
        Users.selectAll().where { Users.id eq uid }.singleOrNull()?.get(Users.isAdmin) == true
    }
}
