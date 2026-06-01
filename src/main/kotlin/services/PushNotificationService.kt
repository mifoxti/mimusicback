package com.example.services

import com.example.config.absolutePublicUrl
import com.example.config.getenv
import com.example.database.PushDeviceTokens
import com.example.database.Users
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import org.slf4j.LoggerFactory
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.time.OffsetDateTime

private val log = LoggerFactory.getLogger("PushNotifications")
private val pushJson = Json { ignoreUnknownKeys = true }

const val PUSH_TYPE_FRIEND_REQUEST = "friend_request"
const val PUSH_TYPE_FRIEND_ACCEPTED = "friend_accepted"
const val PUSH_TYPE_COLISTEN_INVITE = "colisten_invite"
const val PUSH_TYPE_ADMIN_MESSAGE = "admin_message"

fun registerPushDeviceToken(userId: Long, token: String, platform: String) {
    val t = token.trim()
    if (t.isEmpty()) return
    val plat = platform.trim().lowercase().ifBlank { "android" }
    val now = OffsetDateTime.now()
    transaction {
        val existing = PushDeviceTokens.selectAll()
            .where { PushDeviceTokens.token eq t }
            .singleOrNull()
        if (existing != null) {
            PushDeviceTokens.update({ PushDeviceTokens.token eq t }) {
                it[PushDeviceTokens.userId] = userId
                it[PushDeviceTokens.platform] = plat
                it[PushDeviceTokens.updatedAt] = now
            }
        } else {
            PushDeviceTokens.insert {
                it[PushDeviceTokens.userId] = userId
                it[PushDeviceTokens.token] = t
                it[PushDeviceTokens.platform] = plat
                it[PushDeviceTokens.updatedAt] = now
            }
        }
    }
}

fun unregisterPushDeviceToken(userId: Long, token: String) {
    val t = token.trim()
    if (t.isEmpty()) return
    transaction {
        PushDeviceTokens.deleteWhere {
            (PushDeviceTokens.userId eq userId) and (PushDeviceTokens.token eq t)
        }
    }
}

private fun tokensForUser(userId: Long): List<String> = transaction {
    PushDeviceTokens.selectAll()
        .where { PushDeviceTokens.userId eq userId }
        .map { it[PushDeviceTokens.token] }
        .distinct()
}

private fun actorNickname(actorUserId: Long?): String? = transaction {
    if (actorUserId == null) return@transaction null
    Users.selectAll().where { Users.id eq actorUserId }.singleOrNull()?.get(Users.nickname)
}

fun sendPushForStoredNotification(
    recipientUserId: Long,
    notificationType: Int,
    actorUserId: Long?,
    entityRef: String?,
    notificationId: Long?,
    payloadJson: String?,
) {
    val serverKey = getenv("FCM_SERVER_KEY") ?: return
    val tokens = tokensForUser(recipientUserId)
    if (tokens.isEmpty()) return

    val nick = actorNickname(actorUserId) ?: "MiMusic"
    val (title, body, imageUrl, pushType, extraData) = when (notificationType) {
        10 -> PushContent(
            "Новая заявка в друзья",
            "@$nick отправил(а) вам заявку",
            actorUserId?.let { absolutePublicUrl("/users/$it/avatar") },
            PUSH_TYPE_FRIEND_REQUEST,
            emptyMap(),
        )
        11 -> PushContent(
            "Заявка принята",
            "@$nick принял(а) вашу заявку в друзья",
            actorUserId?.let { absolutePublicUrl("/users/$it/avatar") },
            PUSH_TYPE_FRIEND_ACCEPTED,
            emptyMap(),
        )
        20 -> {
            val roomId = entityRef?.removePrefix("colisten_room_invite:")?.trim().orEmpty()
            PushContent(
                "Совместное прослушивание",
                "@$nick приглашает вас в комнату",
                actorUserId?.let { absolutePublicUrl("/users/$it/avatar") },
                PUSH_TYPE_COLISTEN_INVITE,
                if (roomId.isNotEmpty()) mapOf("roomId" to roomId) else emptyMap(),
            )
        }
        NOTIFICATION_TYPE_ADMIN_MESSAGE -> {
            val payload = payloadJson?.let {
                try {
                    pushJson.decodeFromString<AdminNotificationPayload>(it)
                } catch (_: Exception) {
                    null
                }
            }
            PushContent(
                payload?.title?.takeIf { it.isNotBlank() } ?: "MiMusic",
                payload?.body?.takeIf { it.isNotBlank() } ?: "Новое сообщение",
                absolutePublicUrl(payload?.imageUrl),
                PUSH_TYPE_ADMIN_MESSAGE,
                emptyMap(),
            )
        }
        else -> PushContent("MiMusic", "Новое уведомление", null, "unknown", emptyMap())
    }

    val data = buildJsonObject {
        put("type", pushType)
        notificationId?.let { put("notificationId", it.toString()) }
        actorUserId?.let { put("actorUserId", it.toString()) }
        nick.let { put("actorNickname", it) }
        extraData.forEach { (k, v) -> put(k, v) }
    }

    tokens.forEach { token ->
        try {
            sendFcmLegacy(
                serverKey = serverKey,
                token = token,
                title = title,
                body = body,
                imageUrl = imageUrl,
                data = data,
            )
        } catch (e: Exception) {
            log.warn("FCM send failed for user {} token …{}: {}", recipientUserId, token.takeLast(8), e.message)
        }
    }
}

private data class PushContent(
    val title: String,
    val body: String,
    val imageUrl: String?,
    val pushType: String,
    val extraData: Map<String, String>,
)

private fun sendFcmLegacy(
    serverKey: String,
    token: String,
    title: String,
    body: String,
    imageUrl: String?,
    data: JsonObject,
) {
    val notification = buildJsonObject {
        put("title", title)
        put("body", body)
        imageUrl?.let { put("image", it) }
    }
    val root = buildJsonObject {
        put("to", token)
        put("priority", "high")
        put("notification", notification)
        put("data", data)
    }
    val payload = pushJson.encodeToString(JsonObject.serializer(), root)

    val conn = URL("https://fcm.googleapis.com/fcm/send").openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.doOutput = true
    conn.connectTimeout = 15_000
    conn.readTimeout = 15_000
    conn.setRequestProperty("Authorization", "key=$serverKey")
    conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
    OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload) }
    val code = conn.responseCode
    if (code !in 200..299) {
        val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
        throw IllegalStateException("FCM HTTP $code: ${err.take(300)}")
    }
}

suspend fun sendPushForStoredNotificationAsync(
    recipientUserId: Long,
    notificationType: Int,
    actorUserId: Long?,
    entityRef: String?,
    notificationId: Long?,
    payloadJson: String?,
) = withContext(Dispatchers.IO) {
    sendPushForStoredNotification(
        recipientUserId,
        notificationType,
        actorUserId,
        entityRef,
        notificationId,
        payloadJson,
    )
}
