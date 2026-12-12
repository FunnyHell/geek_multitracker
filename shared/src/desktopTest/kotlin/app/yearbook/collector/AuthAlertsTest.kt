package app.yearbook.collector

import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals

class AuthAlertsTest {
    @Test
    fun notifiesOnceRemindsLaterAndClears() {
        var now = 1_000L
        val a = AuthAlerts(JdbcSqlPort.withSchema()) { now }
        assertEquals(AuthProblem("MyAnimeList", "устарел"), a.failed("mal", "устарел"))
        now += 3_600_000
        assertEquals(null, a.failed("mal", "устарел"), "каждый час не напоминаем")
        now += 3 * 24 * 3_600_000L
        assertEquals("MyAnimeList", a.failed("mal", "устарел | 403")?.service)
        assertEquals(listOf(AuthProblem("MyAnimeList", "устарел | 403")), a.current())
        assertEquals(null, a.failed("metadata", "ключ"), "каталоги — не вход пользователя")

        a.failed("steam:7656", "ключ")
        a.worked("mal")
        assertEquals(listOf("Steam"), a.current().map { it.service })
        a.retain(listOf("spotify"))
        assertEquals(emptyList(), a.current(), "отключённый сервис внимания не требует")
    }
}
