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
import app.yearbook.collector.mal.*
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

    /** MAL с памятью: PATCH меняет список, как на сайте. */
    private inner class LiveMal(vararg entries: MalEntry) : MalApi {
        val anime = entries.associateBy { it.malId }.toMutableMap()
        val patches = mutableListOf<MalProgressUpdate>()
        override suspend fun me() = 1L to "me"
        override suspend fun animeList() = anime.values.toList()
        override suspend fun mangaList() = emptyList<MalEntry>()
        override suspend fun updateProgress(update: MalProgressUpdate): Long {
            patches += update
            val old = anime[update.malId] ?: entry(update.malId, 0, MalListStatus.PLAN_TO_WATCH, now)
            anime[update.malId] = old.copy(
                status = update.status ?: old.status, progressEpisodes = update.episodes ?: old.progressEpisodes, updatedAtMs = now,
            )
            return now
        }
    }

    private fun entry(id: Long, episodes: Int, status: MalListStatus, updated: Long) = MalEntry(
        MediaKind.ANIME, id, "Title $id", null, null, "tv", 12, null, null, 1440, null, null, listOf("Drama"),
        status, 0, episodes, 0, 0, false, null, null, updated,
    )

    private fun details(id: Long) = MalCatalog.parseDetails(
        MediaKind.ANIME,
        kotlinx.serialization.json.Json.parseToJsonElement("""{"id":$id,"title":"Title $id","num_episodes":12,"average_episode_duration":1440}"""),
    )

    private fun list(api: MalApi?) = MalListService(api, ingest, sql, { now }) { "2026-06-01" }
    private fun watched() = StatsCalculator.compute(AnalyticsRepository(sql) { now }.load(Period.year(2026, 180))).animeEpisodes
    private fun item(api: MalApi?, id: Long) = list(api).list(MediaKind.ANIME).single { it.malId == id }
    private suspend fun mark(api: MalApi?, id: Long, value: Int) { now += 60_000; list(api).setProgress(item(api, id), value) }

    @Test
    fun localListWorksWithoutMal() = runBlocking {
        list(null).addToList(details(1), MalListStatus.WATCHING)
        mark(null, 1, 1); mark(null, 1, 3); mark(null, 1, 2); mark(null, 1, 3)
        assertEquals(3, watched(), "откат и повтор не считаются дважды")
        assertEquals(MalListStatus.WATCHING, item(null, 1).status)
        mark(null, 1, 12)
        assertEquals(MalListStatus.COMPLETED, item(null, 1).status)
        now += 1
        list(null).addToList(details(2), MalListStatus.COMPLETED)
        assertEquals(12, item(null, 2).progress)
        assertEquals(12, watched(), "просмотренное когда-то раньше не попадает в этот год")
        now += 1
        list(null).setStatus(item(null, 2), MalListStatus.DROPPED)
        assertEquals(MalListStatus.DROPPED, item(null, 2).status)
        list(null).removeLocal(item(null, 1))
        assertEquals(0, watched())
        assertEquals(0L, count("SELECT COUNT(*) FROM integration_account"))
    }

    @Test
    fun loginMergesListsAndAsksOnlyAboutDisputes() = runBlocking {
        val old = now - 30 * Calendar.DAY_MS
        for (id in 1L..4L) { now += 1; list(null).addToList(details(id), MalListStatus.WATCHING) }
        mark(null, 1, 5)      // в MAL столько же
        mark(null, 2, 4)      // в MAL 9: спор
        mark(null, 3, 6)      // в MAL 2: спор
        mark(null, 4, 3)      // в MAL нет
        assertEquals(18, watched())
        val w = MalListStatus.WATCHING
        val mal = LiveMal(entry(1, 5, w, old), entry(2, 9, w, old), entry(3, 2, w, old), entry(5, 7, w, old))
        assertTrue(MalMerge(mal, ingest, sql).pending().isEmpty(), "до импорта списка MAL спрашивать не о чем")

        now += 60_000
        val c = MalCollector(mal, ingest, sql)
        c.collect()
        assertTrue(mal.patches.isEmpty(), "без выбора пользователя в MAL ничего не уходит")
        val merge = MalMerge(mal, ingest, sql)
        val pending = merge.pending().associateBy { it.here.malId }
        assertEquals(setOf(2L, 3L, 4L), pending.keys)
        assertEquals(9, pending.getValue(2).mal!!.progress)
        assertEquals(null, pending.getValue(4).mal)
        assertEquals(5, list(mal).list(MediaKind.ANIME).size, "тайтл из двух списков показывается один раз")
        assertEquals(5 + 9 + 6 + 3 + 7, watched(), "серии из двух списков не складываются")

        merge.resolve(pending.getValue(2), MalChoice.MAL)
        merge.resolve(pending.getValue(3), MalChoice.HERE)
        merge.resolve(pending.getValue(4), MalChoice.KEEP_HERE)
        assertTrue(merge.pending().isEmpty())
        assertEquals(9, item(mal, 2).progress)
        assertEquals(6, mal.anime.getValue(3).progressEpisodes)
        assertEquals(listOf(3L), mal.patches.map { it.malId })
        assertEquals(30, watched())

        mark(mal, 4, 4)       // остался здесь: в MAL не уходит
        mark(mal, 2, 10)      // обычная отметка со входом
        assertEquals(listOf(3L, 2L), mal.patches.map { it.malId })
        now += 60_000
        c.collect()
        assertTrue(merge.pending().isEmpty())
        assertEquals(32, watched())
    }

    @Test
    fun choosingLowerProgressRemovesExtraEpisodes() = runBlocking {
        val mal = LiveMal(entry(1, 9, MalListStatus.WATCHING, now - Calendar.DAY_MS), entry(2, 2, MalListStatus.WATCHING, now - Calendar.DAY_MS))
        list(null).addToList(details(1), MalListStatus.WATCHING)
        now += 1
        list(null).addToList(details(2), MalListStatus.WATCHING)
        mark(null, 1, 4); mark(null, 2, 6)
        now += 60_000
        MalCollector(mal, ingest, sql).collect()
        val merge = MalMerge(mal, ingest, sql)
        for (p in merge.pending()) merge.resolve(p, if (p.here.malId == 1L) MalChoice.HERE else MalChoice.MAL)
        assertEquals(4 + 2, watched())
    }

    @Test
    fun marksMadeOfflineGoToMalWhenNothingChangedThere() = runBlocking {
        val mal = LiveMal(entry(1, 5, MalListStatus.WATCHING, now - Calendar.DAY_MS))
        MalCollector(mal, ingest, sql).collect()
        assertEquals(5, watched())
        mark(null, 1, 7)      // устройство без входа: список MAL пришёл синхронизацией
        assertEquals(7, watched())
        assertEquals(7, item(null, 1).progress)
        now += 60_000
        MalCollector(mal, ingest, sql).collect()
        assertEquals(7, mal.anime.getValue(1).progressEpisodes)
        assertTrue(MalMerge(mal, ingest, sql).pending().isEmpty())
        mark(mal, 1, 8)
        assertEquals(8, watched())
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
