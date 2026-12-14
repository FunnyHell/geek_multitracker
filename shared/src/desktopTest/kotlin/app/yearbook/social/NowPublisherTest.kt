package app.yearbook.social

import app.yearbook.Settings
import app.yearbook.core.FixedOffsetClock
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.ingest.GameKey
import app.yearbook.ingest.Ingest
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class NowPublisherTest {
    private var now = 10_000_000L
    private val sql = JdbcSqlPort.withSchema()
    private val identity = DeviceIdentity.load(sql) { now }
    private val ingest = Ingest(sql, SyncWriter(sql, identity) { now }, FixedOffsetClock(180) { now })
    private val settings = Settings(sql)
    private val sent = ArrayList<NowState?>()
    private var online = true
    private var loggedIn = true
    private val p = NowPublisher(sql, settings, identity.deviceId, { now }, { loggedIn }) { if (!online) error("нет сети"); sent += it }

    private fun play(): String {
        val game = ingest.ensureGame(GameKey(title = "Deadlock", steamAppId = 1422450))
        return ingest.openSession(SessionKind.GAME, SessionSource.PROCESS, now, gameId = game)
    }

    @Test
    fun nothingLeavesUntilEnabledAndEachSwitchIsSeparate() = runBlocking {
        play()
        p.music("spotify", "Song", "Artist")
        p.tick()
        assertEquals(emptyList(), sent, "по умолчанию выключено")
        settings[NowPublisher.MUSIC] = "true"
        now += 5_000
        p.tick()
        assertEquals(listOf<NowState?>(NowState(music = NowItem("Song", "Artist", elapsedMs = 5_000))), sent)
        settings[NowPublisher.GAMES] = "true"
        p.tick()
        assertEquals(NowItem("Deadlock", ref = "steam:1422450", elapsedMs = 5_000), sent.last()!!.game)
        settings[NowPublisher.GAMES] = "false"; settings[NowPublisher.MUSIC] = "false"
        p.tick(); p.tick()
        assertEquals(3, sent.size)
        assertEquals(null, sent.last(), "выключили — убрали с сервера, один раз")
        loggedIn = false
        settings[NowPublisher.MUSIC] = "true"
        p.tick()
        assertEquals(3, sent.size, "без входа не отправляем")
    }

    @Test
    fun refreshesOnceAMinuteAndForgetsClosedOrStaleGame() = runBlocking {
        settings[NowPublisher.GAMES] = "true"
        val s = play()
        p.tick(); now += 15_000; p.tick()
        assertEquals(1, sent.size, "ничего не сменилось — не повторяем")
        now += 45_000; ingest.heartbeat(s, now, 0); p.tick()
        assertEquals(60_000, sent.last()!!.game!!.elapsedMs)
        now += 130_000; p.tick()
        assertEquals(null, sent.last(), "пульса нет — игра уже не идёт")
        ingest.heartbeat(s, now, 0); p.tick()
        ingest.closeSession(s, now, 0); p.tick()
        assertEquals(null, sent.last())
    }

    @Test
    fun offlineRetriesOnceAMinute() = runBlocking {
        settings[NowPublisher.MUSIC] = "true"
        p.music("ytm", "Song")
        online = false
        runCatching { p.tick() }
        online = true
        now += 15_000; p.tick()
        assertEquals(0, sent.size)
        now += 45_000; p.tick()
        assertEquals(1, sent.size)
        p.music("ytm", "Song", "Artist"); p.tick()
        assertEquals(NowItem("Song", "Artist", elapsedMs = 60_000), sent.last()!!.music, "исполнитель пришёл позже — трек тот же")
    }

    @Test
    fun jsonRoundTripAddsAgeAndSkipsGarbage() {
        val s = NowState(NowItem("Deadlock", ref = "steam:1", elapsedMs = 1_000), NowItem("Song", "Artist"))
        val text = """[{"nick":"bob","ageMs":500,"now":${s.toJson()}},{"nick":"eve","now":{"game":{"n":" "},"other":1}},{"nick":"x","now":5}]"""
        val f = FriendNow.parse(text).single()
        assertEquals("bob", f.nick)
        assertEquals(1_500, f.state.game!!.elapsedMs)
        assertEquals("Artist", f.state.music!!.by)
    }
}
