package app.yearbook.collector

import app.yearbook.analytics.AnalyticsRepository
import app.yearbook.analytics.StatsCalculator
import app.yearbook.collector.music.MusicCatalog
import app.yearbook.collector.youtube.PlaybackTracker
import app.yearbook.collector.youtube.TrackCandidate
import app.yearbook.collector.youtube.YouTubeStore
import app.yearbook.collector.youtube.YtMusicMatcher
import app.yearbook.collector.youtube.YtSource
import app.yearbook.core.Calendar
import app.yearbook.core.Period
import app.yearbook.core.WallClock
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Путь целиком: прослушивание в YouTube Music → распознанный трек → общая статистика со Spotify. */
class YtMusicMatcherTest {
    private val sql = JdbcSqlPort.withSchema()
    private var now = Calendar.startOfDayUtc(app.yearbook.core.CivilDate(2026, 5, 1), 0)
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
    private val store = YouTubeStore(sql, writer, object : WallClock { override fun nowMs() = now; override fun utcOffsetMinutes(epochMs: Long) = 0 })
    private val tracker = PlaybackTracker(store, "WINDOW") { now }
    private var catalog = listOf<TrackCandidate>()
    private val matcher = YtMusicMatcher(sql, writer, { catalog }, { MusicCatalog.DeezerTrack(listOf(MusicCatalog.DeezerArtist(7, "Doja Cat", "img")), 9, "2020-01-23") }, { now })

    private fun listen(title: String, artist: String?, sec: Int) {
        tracker.onPlaying(YtSource.YTM, title, artist, trackSec = sec); now += sec * 1000L; tracker.onStopped(); now += 60_000
    }

    private fun spotify(trackId: String, title: String, artistId: String, artist: String, isrc: String, sec: Int) = writer.write {
        upsert("artist", mapOf("id" to artistId, "spotify_id" to "s-$artistId", "name" to artist))
        upsert("track", mapOf("id" to trackId, "spotify_id" to "s-$trackId", "name" to title, "duration_ms" to sec * 1000L, "isrc" to isrc))
        upsert("track_artist", mapOf("id" to "ta-$trackId", "track_id" to trackId, "artist_id" to artistId, "position" to 0L))
        upsert("integration_account", mapOf("id" to "acc", "provider" to "SPOTIFY", "external_user_id" to "me", "display_name" to "me"))
        upsert("spotify_play", mapOf("id" to "p-$trackId", "account_id" to "acc", "track_id" to trackId, "started_at" to now, "played_at" to now, "ms_played" to sec * 1000L, "utc_offset_min" to 0L, "source" to "RECENTLY_PLAYED"))
    }

    private fun stats() = StatsCalculator.compute(AnalyticsRepository(sql) { now }.load(Period.year(2026, 0)))
    private val boss = TrackCandidate("Boss Bitch", listOf("Doja Cat"), 134, "Birds of Prey", "cover", "USAT1", deezerId = 5, rank = 800_000)

    @Test
    fun sameTrackFromBothServicesIsOneRow() = runBlocking {
        spotify("t1", "Boss Bitch", "a1", "Doja Cat", "USAT1", 134)
        now += 600_000
        listen("Boss Bitch", "Doja Cat", 134)
        listen("Неизвестное", "Кто-то", 100)
        matcher.collect()
        val s = stats()
        assertEquals(listOf("t1" to 2), s.topTracks.map { it.id to it.count })
        assertEquals(listOf("Doja Cat" to 2), s.topArtists.map { it.name to it.count })
        assertEquals(2 * 134_000L, s.musicTotalMs)
        assertEquals(1, s.ytmPlays) // только нераспознанное
        assertEquals(234_000L, s.ytmTotalMs)
        assertEquals(listOf("Неизвестное"), matcher.unmatched().map { it.title })
        // Не музыка: время уходит в видео.
        matcher.ignore("Неизвестное", "Кто-то")
        assertEquals(0, stats().ytmPlays); assertEquals(100_000L, stats().videoMs)
        assertTrue(matcher.unmatched().isEmpty())
    }

    @Test
    fun trackKnownOnlyFromYouTubeMergesWhenSpotifyBringsIt() = runBlocking {
        catalog = listOf(boss)
        listen("Boss Bitch", "Doja Cat", 134)
        matcher.collect()
        assertEquals("Doja Cat", stats().topArtists.single().name)
        assertEquals("Birds of Prey", stats().topAlbums.single().name)
        spotify("t1", "Boss Bitch", "a1", "Doja Cat", "USAT1", 134)
        assertEquals(2, stats().topTracks.size)
        matcher.collect()
        assertEquals(listOf("t1" to 2), stats().topTracks.map { it.id to it.count })
        assertEquals(listOf("a1" to 2), stats().topArtists.map { it.id to it.count })
    }

    @Test
    fun manualChoiceStays() = runBlocking {
        spotify("t1", "Boss Bitch", "a1", "Doja Cat", "USAT1", 134)
        now += 600_000
        listen("bb", null, 134)
        matcher.collect()
        assertEquals(1, matcher.unmatched().size)
        matcher.choose("bb", "", matcher.search("boss doja").single())
        listen("bb", null, 134); matcher.collect()
        assertEquals(3, stats().topTracks.single().count)
        assertEquals(2, matcher.titlesOf("t1").single().plays)
    }

    @Test
    fun repeatIsAnotherListen() {
        repeat(21) { tracker.onPlaying(YtSource.YTM, "Song", "Band", trackSec = 90); now += 10_000 }
        tracker.onStopped()
        assertEquals(2, store.count())
    }

    @Test
    fun pauseDoesNotSplitListen() {
        tracker.onPlaying(YtSource.YTM, "Song"); now += 30_000
        tracker.onPlaying(YtSource.YTM, "Song", "Band", trackSec = 90)
        tracker.onStopped(); now += 120_000; tracker.onStopped()
        tracker.onPlaying(YtSource.YTM, "Song", "Band"); now += 60_000; tracker.onStopped()
        val rows = sql.query("SELECT duration_sec, channel, track_sec FROM yt_watch") { Triple(it.long(0), it.string(1), it.long(2)) }
        assertEquals(listOf(Triple(90L, "Band", 90L)), rows)
        now += 11 * 60_000; tracker.onPlaying(YtSource.YTM, "Song", "Band"); now += 30_000; tracker.onStopped()
        assertEquals(2, store.count())
    }
}
