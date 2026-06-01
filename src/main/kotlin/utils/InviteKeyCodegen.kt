package com.example.utils

import kotlin.random.Random

private val inviteKeyBodyRegex = Regex("^[A-Z0-9]{5}-[A-Z0-9]{5}-[A-Z0-9]{5}$")

fun generateInviteKeyBody(): String {
    val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    fun segment(): String = List(5) { alphabet[Random.nextInt(alphabet.length)] }.joinToString("")
    return "${segment()}-${segment()}-${segment()}"
}

fun isValidInviteKeyBody(normalized: String): Boolean = inviteKeyBodyRegex.matches(normalized)
