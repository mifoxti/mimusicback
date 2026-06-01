package com.example.features.push

import com.example.services.registerPushDeviceToken
import com.example.services.unregisterPushDeviceToken
import com.example.utils.currentUserId
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable

@Serializable
data class PushRegisterRemote(
    val token: String,
    val platform: String = "android",
)

@Serializable
data class PushUnregisterRemote(
    val token: String,
)

fun Application.configurePushRouting() {
    routing {
        post("/push/register") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val body = try {
                call.receive<PushRegisterRemote>()
            } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid body")
                return@post
            }
            if (body.token.isBlank()) {
                call.respond(HttpStatusCode.BadRequest, "token required")
                return@post
            }
            registerPushDeviceToken(uid, body.token, body.platform)
            call.respond(HttpStatusCode.NoContent)
        }

        post("/push/unregister") {
            val uid = call.currentUserId()?.toLong() ?: run {
                call.respond(HttpStatusCode.Unauthorized, "Missing or invalid token")
                return@post
            }
            val body = try {
                call.receive<PushUnregisterRemote>()
            } catch (_: Exception) {
                call.respond(HttpStatusCode.BadRequest, "Invalid body")
                return@post
            }
            unregisterPushDeviceToken(uid, body.token)
            call.respond(HttpStatusCode.NoContent)
        }
    }
}
