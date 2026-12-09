package app.yearbook.collector

import app.yearbook.auth.OAuthProvider
import app.yearbook.auth.Pkce
import app.yearbook.collector.usage.AppUsageSession
import app.yearbook.collector.usage.UsageEvent
import app.yearbook.collector.usage.UsageEvent.Type.BACKGROUND
import app.yearbook.collector.usage.UsageEvent.Type.FOREGROUND
import app.yearbook.collector.usage.UsageEvent.Type.SCREEN_OFF
import app.yearbook.collector.usage.UsageSessionBuilder
import app.yearbook.core.FixedOffsetClock
import app.yearbook.domain.HabitCategory
import app.yearbook.domain.HabitUnit
import app.yearbook.habits.HabitService
import app.yearbook.ingest.Ingest
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncEngine
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HabitsUsageAuthTest {

    @Test
    fun usageEventsBecomeSessions() {
        val events = listOf(
            UsageEvent("game.a", 0, FOREGROUND), UsageEvent("game.a", 60_000, BACKGROUND),
            UsageEvent("game.a", 70_000, FOREGROUND),                          // вернулся через 10 c — та же сессия
            UsageEvent("other", 200_000, FOREGROUND),                          // не в списке — закрывает
            UsageEvent("reader", 300_000, FOREGROUND), UsageEvent("reader", 400_000, SCREEN_OFF),
            UsageEvent("game.a", 500_000, FOREGROUND), UsageEvent("game.a", 505_000, BACKGROUND), // короче минимума
            UsageEvent("reader", 900_000, FOREGROUND),
        )
        val s = UsageSessionBuilder.build(events, setOf("game.a", "reader"), upTo = 960_000)
        assertEquals(
            listOf(AppUsageSession("game.a", 0, 200_000), AppUsageSession("reader", 300_000, 400_000), AppUsageSession("reader", 900_000, 960_000)),
            s,
        )
    }

    @Test
    fun timerSurvivesAndSyncsToOtherDevice() {
        var now = 1_000_000L
        fun node(): Triple<JdbcSqlPort, HabitService, SyncEngine> {
            val sql = JdbcSqlPort.withSchema()
            val id = DeviceIdentity.load(sql) { now }
            val writer = SyncWriter(sql, id) { now }
            return Triple(sql, HabitService(sql, Ingest(sql, writer, FixedOffsetClock(180) { now }), { now }), SyncEngine(sql, id.hlc) { now })
        }
        val (_, phoneHabits, phoneSync) = node()
        val (pcSql, pcHabits, pcSync) = node()
        val habit = phoneHabits.createHabit("Японский", HabitCategory.STUDY, HabitUnit.TIME, 0xFF3366FF, "school")
        val session = phoneHabits.start(habit)
        assertEquals(session, phoneHabits.start(habit), "Повторный старт не плодит таймеры")

        pcSync.apply(phoneSync.changesFor(pcSync.localVector(), 1000))
        assertEquals(listOf("Японский"), pcHabits.runningTimers().map { it.habitName })

        now += 45 * 60_000
        pcHabits.stop(pcHabits.runningTimers().single().sessionId)
        phoneSync.apply(pcSync.changesFor(phoneSync.localVector(), 1000))
        assertTrue(phoneHabits.runningTimers().isEmpty())
        val ended = pcSql.query("SELECT ended_at - started_at FROM activity_session") { it.long(0)!! }.single()
        assertEquals(45 * 60_000L, ended)

        val manual = pcHabits.addManual(habit, now - 3_600_000, now - 1_800_000, 20.0, "Глава 3", listOf("учёба", "Учёба ", "jlpt"))
        assertEquals(2L, pcSql.query("SELECT COUNT(*) FROM session_tag WHERE session_id = ?", listOf(manual)) { it.long(0)!! }.first())
    }

    @Test
    fun pkceS256MatchesRfc7636Example() {
        // RFC 7636, приложение B.
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val challenge = Pkce.base64Url(app.yearbook.core.Hashing.sha256(verifier.encodeToByteArray()))
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", challenge)
        val p = Pkce.generate(OAuthProvider.ChallengeMethod.PLAIN)
        assertEquals(p.verifier, p.challenge)
        assertEquals(128, p.verifier.length)
    }

    @Test
    fun redirectIsCheckedAgainstState() {
        val provider = OAuthProvider.spotify("cid", "http://127.0.0.1:43123/callback")
        val pkce = Pkce.generate(provider.challengeMethod)
        val url = Pkce.authorizationUrl(provider, pkce)
        assertTrue(url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A43123%2Fcallback"))
        assertTrue(url.contains("scope=user-read-recently-played%20"))
        assertEquals("abc", Pkce.parseRedirect("http://127.0.0.1:43123/callback?code=abc&state=${pkce.state}", pkce.state).getOrThrow())
        assertTrue(Pkce.parseRedirect("http://x/cb?code=abc&state=evil", pkce.state).isFailure)
        assertTrue(Pkce.parseRedirect("http://x/cb?error=access_denied&state=${pkce.state}", pkce.state).isFailure)
    }
}
