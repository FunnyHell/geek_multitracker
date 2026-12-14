package app.yearbook.collector

import app.yearbook.analytics.ActivityFilter
import app.yearbook.analytics.AnalyticsRepository
import app.yearbook.analytics.StatsCalculator
import app.yearbook.analytics.narrow
import app.yearbook.collector.music.GenreQuery
import app.yearbook.collector.music.MusicGenreCollector
import app.yearbook.core.Period
import app.yearbook.domain.GenreDomain
import app.yearbook.ingest.Ingest
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MusicGenreCollectorTest {
    private val sql = JdbcSqlPort.withSchema()
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { 0L }) { 0L }
    private val year = Period.year(2026, 180)

    private fun seed() = writer.write {
        upsert("integration_account", mapOf("id" to "acc", "provider" to "SPOTIFY", "external_user_id" to "me", "display_name" to "me"))
        for ((i, minutes) in listOf(1L, 30L, 5L).withIndex()) {
            upsert("artist", mapOf("id" to "a$i", "spotify_id" to if (i == 2) "deezer:77" else "s$i", "name" to "Artist $i"))
            upsert("track", mapOf("id" to "t$i", "spotify_id" to "st$i", "name" to "Track $i", "duration_ms" to minutes * 60_000, "isrc" to "ISRC$i"))
            upsert("track_artist", mapOf("id" to "ta$i", "track_id" to "t$i", "artist_id" to "a$i", "position" to 0L))
            val at = year.start + i * 3_600_000L
            upsert(
                "spotify_play",
                mapOf("id" to "p$i", "account_id" to "acc", "track_id" to "t$i", "started_at" to at, "played_at" to at,
                    "ms_played" to minutes * 60_000, "utc_offset_min" to 180L, "source" to "RECENTLY_PLAYED"),
            )
        }
    }

    @Test
    fun fillsGenresForMostPlayedFirstAndFilterUsesThem() = runBlocking {
        seed()
        val asked = ArrayList<GenreQuery>()
        val c = MusicGenreCollector(sql, writer, Ingest(sql, writer, app.yearbook.core.FixedOffsetClock(180) { 0L }), { q ->
            asked += q
            when (q.name) { "Artist 1" -> listOf("Phonk", "hip hop"); "Artist 2" -> listOf("hip hop"); else -> emptyList() }
        })
        c.collect()
        assertEquals(listOf("Artist 1", "Artist 2", "Artist 0"), asked.map { it.name })
        assertEquals(GenreQuery("Artist 1", "s1", listOf("ISRC1")), asked[0])
        assertEquals(null, asked[1].spotifyId, "id Deezer в ссылку Spotify не подставляется")
        c.collect()
        assertEquals(3, asked.size, "найденных и ненайденных второй раз не спрашиваем")

        val data = AnalyticsRepository(sql) { year.end }.load(year)
        val genre = StatsCalculator.compute(data.narrow(ActivityFilter(GenreDomain.MUSIC, "Hip Hop")))
        assertEquals(35 * 60_000L, genre.musicTotalMs, "регистр жанра не важен")
        assertEquals(listOf("Artist 1", "Artist 2"), genre.topArtists.map { it.name })
        assertTrue(StatsCalculator.compute(data.narrow(ActivityFilter(GenreDomain.MUSIC, source = "YTM"))).topTracks.isEmpty())
        assertEquals(0, StatsCalculator.compute(data.narrow(ActivityFilter(GenreDomain.GAME, "hip hop"))).playCount)
    }

    @Test
    fun networkErrorStopsTheRunAndIsRetried() = runBlocking {
        seed()
        var calls = 0
        val c = MusicGenreCollector(sql, writer, Ingest(sql, writer, app.yearbook.core.FixedOffsetClock(180) { 0L }), { calls++; error("нет сети") })
        c.collect()
        assertEquals(1, calls)
        c.collect()
        assertEquals(2, calls)
    }
}
