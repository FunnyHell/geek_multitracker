package app.yearbook.collector

import app.yearbook.sql.SqlPort

/** Сервис перестал принимать вход или ключ: [service] — подпись для пользователя, [reason] — что ответил сервис. */
data class AuthProblem(val service: String, val reason: String)

/**
 * Какие подключения требуют внимания. Хранится в local_state: отметку ставит демон или фоновая работа телефона,
 * а показывает окно. Уведомление — при появлении проблемы и затем не чаще раза в три дня.
 */
class AuthAlerts(private val sql: SqlPort, private val nowMs: () -> Long) {
    private companion object {
        const val KEY = "auth.problem:"
        const val REMIND_MS = 3 * 24 * 3_600_000L
        val SERVICES = mapOf("spotify" to "Spotify", "mal" to "MyAnimeList", "steam" to "Steam")
    }

    private fun service(collectorId: String): String? = SERVICES[collectorId.substringBefore(':')]

    /** Проблема, о которой пора уведомить; null — уже сообщали или это не подключение пользователя. */
    fun failed(collectorId: String, reason: String): AuthProblem? {
        val service = service(collectorId) ?: return null
        val notifiedAt = sql.query("SELECT value FROM local_state WHERE key = ?", listOf(KEY + service)) { it.string(0) }
            .firstOrNull()?.substringBefore('|')?.toLongOrNull()
        val remind = notifiedAt == null || nowMs() - notifiedAt >= REMIND_MS
        sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(KEY + service, "${if (remind) nowMs() else notifiedAt}|$reason"),
        )
        return AuthProblem(service, reason).takeIf { remind }
    }

    fun worked(collectorId: String) { service(collectorId)?.let(::clear) }
    fun clear(service: String) = sql.execute("DELETE FROM local_state WHERE key = ?", listOf(KEY + service))

    /** Оставить только подключённые сервисы: отключённый внимания не требует. */
    fun retain(collectorIds: List<String>) {
        val present = collectorIds.mapNotNull(::service).toSet()
        current().filter { it.service !in present }.forEach { clear(it.service) }
    }

    fun current(): List<AuthProblem> = sql.query("SELECT key, value FROM local_state WHERE key LIKE '$KEY%' ORDER BY key") {
        AuthProblem(it.string(0)!!.removePrefix(KEY), it.string(1).orEmpty().substringAfter('|'))
    }
}
