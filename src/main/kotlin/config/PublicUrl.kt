package com.example.config

/** Публичный URL API для абсолютных ссылок в push и рассылках (env `PUBLIC_BASE_URL`). */
fun publicBaseUrl(): String {
    val raw = getenv("PUBLIC_BASE_URL")?.trim()?.trimEnd('/') ?: "http://127.0.0.1:8080"
    return raw
}

fun absolutePublicUrl(pathOrUrl: String?): String? {
    val raw = pathOrUrl?.trim().orEmpty()
    if (raw.isEmpty()) return null
    if (raw.startsWith("http://") || raw.startsWith("https://")) return raw
    val base = publicBaseUrl()
    return if (raw.startsWith("/")) "$base$raw" else "$base/$raw"
}
