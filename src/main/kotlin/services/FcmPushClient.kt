package com.example.services

import com.example.config.getenv
import com.google.auth.oauth2.GoogleCredentials
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.File
import java.io.FileInputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

private val fcmLog = LoggerFactory.getLogger("FcmPushClient")
private val fcmJson = Json { ignoreUnknownKeys = true }

private const val FCM_SCOPE = "https://www.googleapis.com/auth/firebase.messaging"

/**
 * Отправка через FCM HTTP v1 (service account) или Legacy API (server key).
 */
object FcmPushClient {
    private val v1: V1Config? by lazy { V1Config.load() }

    fun isConfigured(): Boolean = v1 != null || !getenv("FCM_SERVER_KEY").isNullOrBlank()

    fun send(
        deviceToken: String,
        title: String,
        body: String,
        imageUrl: String?,
        data: JsonObject,
        dataOnly: Boolean = false,
    ) {
        val legacyKey = getenv("FCM_SERVER_KEY")?.trim().orEmpty()
        when {
            v1 != null -> v1!!.send(deviceToken, title, body, imageUrl, data, dataOnly)
            legacyKey.isNotEmpty() -> sendFcmLegacy(legacyKey, deviceToken, title, body, imageUrl, data, dataOnly)
            else -> fcmLog.debug("FCM not configured; skip push")
        }
    }
}

private class V1Config(
    val projectId: String,
    private val credentials: GoogleCredentials,
) {
    fun send(
        deviceToken: String,
        title: String,
        body: String,
        imageUrl: String?,
        data: JsonObject,
        dataOnly: Boolean,
    ) {
        credentials.refreshIfExpired()
        val accessToken = credentials.accessToken.tokenValue
        val payload = buildJsonObject {
            put(
                "message",
                buildJsonObject {
                    put("token", deviceToken)
                    if (!dataOnly) {
                        put(
                            "notification",
                            buildJsonObject {
                                put("title", title)
                                put("body", body)
                                imageUrl?.let { put("image", it) }
                            },
                        )
                    }
                    put(
                        "data",
                        buildJsonObject {
                            data.forEach { (key, value) ->
                                put(key, value.fcmDataValue())
                            }
                        },
                    )
                    put(
                        "android",
                        buildJsonObject {
                            put("priority", "HIGH")
                        },
                    )
                },
            )
        }
        val encoded = fcmJson.encodeToString(JsonObject.serializer(), payload)
        val url = URL("https://fcm.googleapis.com/v1/projects/$projectId/messages:send")
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("Authorization", "Bearer $accessToken")
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(encoded) }
        val code = conn.responseCode
        if (code !in 200..299) {
            val err = conn.errorStream?.bufferedReader()?.readText().orEmpty()
            throw IllegalStateException("FCM v1 HTTP $code: ${err.take(400)}")
        }
    }

    companion object {
        fun load(): V1Config? {
            val path = getenv("FCM_SERVICE_ACCOUNT_FILE")?.trim().orEmpty()
            if (path.isEmpty()) return null
            val file = File(path)
            if (!file.isFile) {
                fcmLog.warn("FCM_SERVICE_ACCOUNT_FILE not found: {}", file.absolutePath)
                return null
            }
            return try {
                val root = fcmJson.parseToJsonElement(file.readText()).jsonObject
                val projectId = root["project_id"]?.jsonPrimitive?.content?.trim().orEmpty()
                    .ifEmpty { getenv("FCM_PROJECT_ID")?.trim().orEmpty() }
                if (projectId.isEmpty()) {
                    fcmLog.warn("FCM: project_id missing in service account JSON")
                    return null
                }
                val credentials = GoogleCredentials.fromStream(FileInputStream(file))
                    .createScoped(listOf(FCM_SCOPE))
                V1Config(projectId, credentials)
            } catch (e: Exception) {
                fcmLog.error("FCM v1 init failed: {}", e.message)
                null
            }
        }
    }
}

private fun JsonElement.fcmDataValue(): String = when (this) {
    is JsonPrimitive -> if (isString) content else content
    else -> toString()
}

private fun sendFcmLegacy(
    serverKey: String,
    token: String,
    title: String,
    body: String,
    imageUrl: String?,
    data: JsonObject,
    dataOnly: Boolean,
) {
    val notification = buildJsonObject {
        put("title", title)
        put("body", body)
        imageUrl?.let { put("image", it) }
    }
    val root = buildJsonObject {
        put("to", token)
        put("priority", "high")
        if (!dataOnly) put("notification", notification)
        put("data", data)
    }
    val payload = fcmJson.encodeToString(JsonObject.serializer(), root)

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
        throw IllegalStateException("FCM legacy HTTP $code: ${err.take(300)}")
    }
}
