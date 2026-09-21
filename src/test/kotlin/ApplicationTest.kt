package com.example

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ApplicationTest {

    @Test
    fun browserEntryPointsServeHtml() = testApplication {
        application {
            configureRouting()
        }
        for (path in listOf("/", "/web", "/web/", "/web/index.html")) {
            val response = client.get(path)
            assertEquals(HttpStatusCode.OK, response.status, path)
            assertEquals(ContentType.Text.Html, response.contentType()?.withoutParameters(), path)
            assertTrue(response.bodyAsText().contains("MiMusic"), path)
        }
    }

    @Test
    fun browserAssetsHaveTheirOwnContentTypes() = testApplication {
        application { configureRouting() }
        client.get("/web/app.js").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertTrue(contentType()?.contentSubtype in listOf("javascript", "x-javascript"))
            assertFalse(bodyAsText().contains("<!DOCTYPE html>", ignoreCase = true))
        }
        client.get("/web/styles.css").apply {
            assertEquals(HttpStatusCode.OK, status)
            assertEquals(ContentType.Text.CSS, contentType()?.withoutParameters())
        }
    }

    @Test
    fun missingResourcesAndApiPathsDoNotReceiveClientHtml() = testApplication {
        application { configureRouting() }
        for (path in listOf("/web/missing.js", "/web/unknown/page", "/missing-api")) {
            assertEquals(HttpStatusCode.NotFound, client.get(path).status, path)
        }
    }

    @Test
    fun browserRoutesDoNotInterceptExistingApis() = testApplication {
        application {
            configureRouting()
            routing {
                get("/tracks") { call.respondText("[]", ContentType.Application.Json) }
                post("/login") { call.respondText("login-api") }
            }
        }
        assertEquals("[]", client.get("/tracks").bodyAsText())
        assertEquals("login-api", client.post("/login").bodyAsText())
    }
}
