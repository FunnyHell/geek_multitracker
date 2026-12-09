package app.yearbook.collector

import app.yearbook.analytics.AnalyticsRepository
import app.yearbook.analytics.StatsCalculator
import app.yearbook.collector.mal.MalApi
import app.yearbook.collector.mal.MalCollector
import app.yearbook.collector.mal.MalHistory
import app.yearbook.collector.mal.MalEntry
import app.yearbook.collector.spotify.NowPlaying
import app.yearbook.collector.spotify.RecentPlay
import app.yearbook.collector.spotify.SpotifyAlbum
import app.yearbook.collector.spotify.SpotifyApi
import app.yearbook.collector.spotify.SpotifyArtistDetails
import app.yearbook.collector.spotify.SpotifyArtistRef
import app.yearbook.collector.spotify.SpotifyCollector
import app.yearbook.collector.spotify.SpotifyTrack
import app.yearbook.collector.spotify.SpotifyWindowTitle
import app.yearbook.collector.steam.SteamApi
import app.yearbook.collector.steam.SteamCollector
import app.yearbook.collector.steam.SteamOwnedGame
import app.yearbook.collector.steam.SteamPresence
import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.core.FixedOffsetClock
import app.yearbook.core.Period
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ingest.Ingest
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CloudCollectorsTest {

    private var now = Calendar.startOfDayUtc(CivilDate(2026, 6, 1), 180) + 20 * Calendar.HOUR_MS
    private val sql = JdbcSqlPort.withSchema()
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
    private val ingest = Ingest(sql, writer, FixedOffsetClock(180) { now })
    private fun count(q: String) = sql.query(q) { it.long(0)!! }.first()

    private class FakeSteam : SteamApi {
        var playing: Long? = null
        var owned = listOf(SteamOwnedGame(570, "Dota 2", 6000, null))
        override suspend fun ownedGames(steamId: String) = owned
        override suspend fun presence(steamId: String) = SteamPresence("me", null, playing, playing?.let { "Dota 2" })
    }

    @Test
    fun steamPresenceBecomesSessionAndSnapshotsAreBaselined() = runBlocking {
        val api = FakeSteam()
        val c = SteamCollector(api, "7656", ingest, sql) { now }
        c.collect()                                     // базовый снимок
        api.playing = 570
        now += 60_000; c.collect()                      // начало
        now += 3_600_000; c.collect()                   // ещё играет
        api.playing = null
        api.owned = listOf(SteamOwnedGame(570, "Dota 2", 6060, null))
        now += 60_000; c.collect()                      // закончил → сессия + снимок
        val s = sql.query("SELECT started_at, ended_at, source FROM activity_session") { Triple(it.long(0)!!, it.long(1)!!, it.string(2)) }.single()
        assertEquals(3_600_000L, s.second - s.first)
        assertEquals("STEAM_PRESENCE", s.third)
        assertEquals(1L, count("SELECT COUNT(*) FROM steam_playtime_snapshot"))
        assertEquals(6060L, count("SELECT playtime_forever_min FROM steam_playtime_snapshot"))
    }

    private val track = SpotifyTrack(
        "t1", "Song", 200_000, false, null, SpotifyAlbum("al1", "Album", "album", "2020", null),
        listOf(SpotifyArtistRef("ar1", "Artist A"), SpotifyArtistRef("ar2", "Artist B")),
    )

    private inner class FakeSpotify : SpotifyApi {
        var recent = emptyList<RecentPlay>()
        var artistCalls = 0
        override suspend fun me() = "user" to "User"
        override suspend fun recentlyPlayed(afterMs: Long?) = recent.filter { afterMs == null || it.playedAtMs > afterMs }
        override suspend fun currentlyPlaying() = NowPlaying(track, true, 5_000, "spotify:playlist:p1", "playlist")
        override suspend fun artist(id: String) = SpotifyArtistDetails(id, id, null, listOf("j-rock")).also { artistCalls++ }
        override suspend fun playlistName(id: String) = "Мой плейлист"
    }

    @Test
    fun spotifyConfirmedPlaysAreIdempotentAndReplaceLivePlays() = runBlocking {
        val api = FakeSpotify()
        val c = SpotifyCollector(api, ingest, sql, { now })
        assertEquals(SpotifyWindowTitle.State.Paused, SpotifyWindowTitle.parse("Spotify Premium"))
        assertEquals(SpotifyWindowTitle.State.Playing("Artist A", "Song - Live"), SpotifyWindowTitle.parse("Artist A - Song - Live"))

        c.onWindowTitle("Artist A - Song")
        now += 100_000
        c.onWindowTitle("Spotify Premium")             // пауза
        assertEquals(1L, count("SELECT COUNT(*) FROM spotify_play WHERE is_provisional = 1 AND is_deleted = 0"))
        assertEquals(105_000L, count("SELECT ms_played FROM spotify_play"))

        api.recent = listOf(
            RecentPlay(track, now + 95_000, "spotify:playlist:p1", "playlist"),
            RecentPlay(track, now + 150_000, "spotify:playlist:p1", "playlist"),   // пропуск: короче трека
        )
        c.collect()
        c.collect()                                     // повтор — без дублей
        assertEquals(2L, count("SELECT COUNT(*) FROM spotify_play WHERE is_deleted = 0"))
        assertEquals(0L, count("SELECT COUNT(*) FROM spotify_play WHERE is_provisional = 1 AND is_deleted = 0"))
        assertEquals(55_000L, count("SELECT ms_played FROM spotify_play WHERE is_deleted = 0 ORDER BY played_at DESC LIMIT 1"))
        assertEquals(2, api.artistCalls)
        assertEquals(2L, count("SELECT COUNT(*) FROM artist WHERE genres_fetched_at IS NOT NULL"))
        assertEquals("Мой плейлист", sql.query("SELECT name FROM playback_context") { it.string(0) }.single())
    }

    private class FakeMal(var episodes: Int, var updated: Long) : MalApi {
        override suspend fun me() = 1L to "me"
        override suspend fun animeList() = listOf(
            MalEntry(
                MediaKind.ANIME, 52991, "Sousou no Frieren", "Frieren", null, "tv", 28, null, null, 1440, null, "2023/fall",
                listOf("Adventure", "Fantasy"), MalListStatus.WATCHING, 0, episodes, 0, 0, false, null, null, updated,
            ),
        )
        override suspend fun mangaList() = emptyList<MalEntry>()
    }

    @Test
    fun malHistoryIsReconstructedAndLaterProgressCounted() = runBlocking {
        val api = FakeMal(episodes = 10, updated = now - 10 * Calendar.DAY_MS)
        val c = MalCollector(api, ingest, sql)
        c.collect()
        now += Calendar.DAY_MS
        api.episodes = 14; api.updated = now
        c.collect()
        c.collect()
        // Базовое наблюдение + одна точка истории (дат нет → день последнего изменения) + новое наблюдение.
        assertEquals(3L, count("SELECT COUNT(*) FROM mal_progress_observation"))
        val stats = StatsCalculator.compute(AnalyticsRepository(sql) { now }.load(Period.year(2026, 180)))
        assertEquals(14, stats.animeEpisodes)
        assertTrue(stats.animeGenres.any { it.name == "Fantasy" })
    }

    @Test
    fun malHistorySpreadsProgressBetweenDates() {
        val until = Calendar.startOfDayUtc(CivilDate(2026, 6, 1), 0)
        val pts = MalHistory.checkpoints(
            MalHistory.Source("m", MalListStatus.COMPLETED, 12, 0, 0, "2026-01-01", "2026-01-12", until),
        ) { 0 }
        assertEquals(12, pts.size)
        assertEquals(1, pts.first().episodes)
        assertEquals(12, pts.last().episodes)
        assertEquals(CivilDate(2026, 1, 1), Calendar.localDate(pts.first().atMs, 0))
        assertEquals(CivilDate(2026, 1, 12), Calendar.localDate(pts.last().atMs, 0))
        assertTrue(pts.zipWithNext().all { (a, b) -> a.atMs < b.atMs } && pts.last().atMs < until)
        // Частичная дата MAL и прогресс без дат.
        assertEquals(CivilDate(2025, 3, 1), MalHistory.parseDate("2025-03"))
        assertEquals(1, MalHistory.checkpoints(MalHistory.Source("m", MalListStatus.WATCHING, 5, 0, 0, null, null, until)) { 0 }.size)
        assertTrue(MalHistory.checkpoints(MalHistory.Source("m", MalListStatus.PLAN_TO_WATCH, 0, 0, 0, null, null, until)) { 0 }.isEmpty())
    }
}
