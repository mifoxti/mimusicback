package com.example.auth

import com.example.utils.sha256Hex
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Passwords use Argon2id v19, 19 MiB, two passes and an independent 128-bit salt. */
object PasswordHash {
    private const val MEMORY = 19456
    private const val ITERATIONS = 2
    private val random = SecureRandom()
    private val encoder = Base64.getEncoder().withoutPadding()
    private val decoder = Base64.getDecoder()
    private val legacy = Regex("^[0-9a-f]{64}$")

    fun needsUpgrade(encoded: String): Boolean = legacy.matches(encoded)

    fun hash(password: String): String {
        val salt = ByteArray(16).also(random::nextBytes)
        val result = derive(password, salt)
        return "\$argon2id\$v=19\$m=$MEMORY,t=$ITERATIONS,p=1\$${encoder.encodeToString(salt)}\$${encoder.encodeToString(result)}"
    }

    fun verify(password: String, encoded: String): Boolean {
        if (needsUpgrade(encoded)) {
            return MessageDigest.isEqual(sha256Hex(password).toByteArray(), encoded.toByteArray())
        }
        return try {
            val parts = encoded.split('$')
            // Accept only the supported, bounded work factor. Do not allocate based on stored input.
            if (parts.size != 6 || parts[1] != "argon2id" || parts[2] != "v=19" ||
                parts[3] != "m=$MEMORY,t=$ITERATIONS,p=1") return false
            val salt = decoder.decode(parts[4])
            val expected = decoder.decode(parts[5])
            salt.size == 16 && expected.size == 32 &&
                MessageDigest.isEqual(derive(password, salt), expected)
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun derive(password: String, salt: ByteArray): ByteArray {
        val parameters = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(MEMORY).withIterations(ITERATIONS).withParallelism(1)
            .withSalt(salt).build()
        val chars = password.toCharArray()
        return try {
            ByteArray(32).also { output ->
                Argon2BytesGenerator().apply { init(parameters) }.generateBytes(chars, output)
            }
        } finally {
            chars.fill('\u0000')
            parameters.clear()
        }
    }
}
