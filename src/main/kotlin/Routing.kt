package com.example

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

fun Application.configureRouting() {
    routing {
        get("/") {
            val index = call.resolveResource("index.html", "static")
            if (index == null) call.respond(HttpStatusCode.NotFound)
            else call.respond(index)
        }
        // Keep browser assets in their own namespace; API paths must never fall
        // through to the client HTML (including missing API endpoints).
        staticResources("/web", "static", index = "index.html")
    }
}
