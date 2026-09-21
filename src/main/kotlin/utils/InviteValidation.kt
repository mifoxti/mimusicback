package com.example.utils

import com.example.config.getenv
import com.example.database.InviteKeys
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.and
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import org.jetbrains.exposed.sql.transactions.transaction
import org.jetbrains.exposed.sql.update
import java.time.OffsetDateTime

/** По умолчанию `true` (закрытая бета). Явно `false` в env — только для локальной отладки. */
fun requireInviteKeyFromEnv(): Boolean {
    val raw = getenv("REQUIRE_INVITE_KEY")?.trim()?.lowercase() ?: return true
    if (raw.isEmpty()) return true
    return raw == "true" || raw == "1" || raw == "yes"
}

/** Статические коды беты из env `BETA_INVITE_CODES` (через запятую); если env пуст — как на клиенте по умолчанию. */
fun betaInviteStaticCodes(): Set<String> {
    val raw = getenv("BETA_INVITE_CODES")
    if (raw.isNullOrBlank()) {
        return setOf("MIMUSIC-BETA-CLOSED-2026", "MIMUSIC-BETA-DEV")
    }
    return raw.split(',').map { it.trim().uppercase() }.filter { it.isNotEmpty() }.toSet()
}

fun normalizeInviteCode(raw: String?): String =
    raw?.trim()?.uppercase()?.replace(Regex("\\s+"), "") ?: ""

private suspend fun inviteExistsInDbActive(normalized: String): Boolean =
    newSuspendedTransaction {
        InviteKeys.selectAll().where {
            (InviteKeys.keyCode eq normalized) and
                InviteKeys.revokedAt.isNull() and
                InviteKeys.redeemedAt.isNull()
        }.any()
    }

/**
 * Регистрация: если `REQUIRE_INVITE_KEY` — ключ обязателен и должен быть в списке или в `invite_keys` без отзыва.
 * Если флаг выключен — пустой ключ допустим; непустой ключ при этом всё равно проверяется.
 */
suspend fun isInviteCodeAccepted(code: String?): Boolean {
    val norm = normalizeInviteCode(code)
    if (!requireInviteKeyFromEnv()) {
        if (norm.isEmpty()) return true
        return norm in betaInviteStaticCodes() || inviteExistsInDbActive(norm)
    }
    if (norm.isEmpty()) return false
    return norm in betaInviteStaticCodes() || inviteExistsInDbActive(norm)
}

/** Статические коды беты можно использовать многократно (не пишутся в `invite_keys`). */
fun isBetaStaticInviteCode(code: String?): Boolean {
    val norm = normalizeInviteCode(code)
    return norm.isNotEmpty() && norm in betaInviteStaticCodes()
}

/**
 * Атомарно помечает ключ использованным в текущей транзакции.
 * @return `true`, если ключ не требовался, статический бета-код или успешное списание из `invite_keys`.
 */
fun redeemInviteKeyInTransaction(code: String?, userId: Long): Boolean {
    val norm = normalizeInviteCode(code)
    if (!requireInviteKeyFromEnv() && norm.isEmpty()) return true
    if (norm.isEmpty()) return false
    if (norm in betaInviteStaticCodes()) return true
    val updated = InviteKeys.update({
        (InviteKeys.keyCode eq norm) and
            InviteKeys.revokedAt.isNull() and
            InviteKeys.redeemedAt.isNull()
    }) {
        it[InviteKeys.redeemedAt] = OffsetDateTime.now()
        it[InviteKeys.redeemedByUserId] = userId
    }
    return updated > 0
}

/** @deprecated Используйте [redeemInviteKeyInTransaction] в одной транзакции с созданием пользователя. */
fun redeemInviteKeyAfterRegister(code: String?, userId: Long) {
    transaction { redeemInviteKeyInTransaction(code, userId) }
}
