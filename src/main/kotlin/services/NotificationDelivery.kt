package com.example.services

import com.example.database.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import java.time.OffsetDateTime

suspend fun insertNotificationAndPush(
    recipientId: Long,
    actorId: Long?,
    type: Int,
    entityRef: String?,
    entityId: Long?,
    payloadJson: String? = null,
    broadcastId: String? = null,
): Long {
    val notificationId = newSuspendedTransaction {
        Notifications.insert {
            it[Notifications.recipientUserId] = recipientId
            it[Notifications.actorUserId] = actorId
            it[Notifications.type] = type
            it[Notifications.entityRef] = entityRef
            it[Notifications.entityId] = entityId
            it[Notifications.payloadJson] = payloadJson
            it[Notifications.broadcastId] = broadcastId
            it[Notifications.readAt] = null
            it[Notifications.createdAt] = OffsetDateTime.now()
        }[Notifications.id]
    }
    CoroutineScope(Dispatchers.IO).launch {
        sendPushForStoredNotification(
            recipientUserId = recipientId,
            notificationType = type,
            actorUserId = actorId,
            entityRef = entityRef,
            notificationId = notificationId,
            payloadJson = payloadJson,
        )
    }
    return notificationId
}
