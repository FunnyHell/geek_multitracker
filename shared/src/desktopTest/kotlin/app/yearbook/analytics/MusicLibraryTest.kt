package app.yearbook.analytics

import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.core.Period
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MusicLibraryTest {
    private val sql = JdbcSqlPort.withSchema()
    private val start = Calendar.startOfDayUtc(CivilDate(2026, 5, 1), 0)
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { start }) { start }

    /** 80 артистов, чем дальше, тем короче прослушивание: последние в топ-50 не попадают. */
    private fun fill() = writer.write {
        upsert("integration_account", mapOf("id" to "acc", "provider" to "SPOTIFY", "external_user_id" to "me", "display_name" to "me"))
        for (i in 1..80) {
            val artist = if (i == 80) "Кино" else "Artist $i"
            upsert("artist", mapOf("id" to "a$i", "spotify_id" to "sa$i", "name" to artist))
            upsert("album", mapOf("id" to "al$i", "spotify_id" to "sal$i", "name" to "Album $i", "album_type" to "ALBUM"))
            upsert("track", mapOf("id" to "t$i", "spotify_id" to "st$i", "name" to if (i == 80) "Звезда" else "Song $i", "album_id" to "al$i", "duration_ms" to 200_000L))
            upsert("track_artist", mapOf("id" to "ta$i", "track_id" to "t$i", "artist_id" to "a$i", "position" to 0L))
            val at = start + i * 300_000L
            upsert("spotify_play", mapOf("id" to "p$i", "account_id" to "acc", "track_id" to "t$i", "started_at" to at, "played_at" to at, "ms_played" to 200_000L - i * 1000, "utc_offset_min" to 0L, "source" to "RECENTLY_PLAYED"))
        }
    }

    @Test
    fun searchSeesEverythingNotOnlyTheTop() {
        fill()
        val found = MusicLibrary.load(sql).search("кино")
        assertEquals(listOf("a80"), found.artists.map { it.item.id })
        // Трек и альбом находятся и по исполнителю.
        assertEquals(listOf("Звезда — Кино"), found.tracks.map { it.title })
        assertEquals(listOf("al80"), found.albums.map { it.item.id })
        assertEquals(120_000L to 1, found.artists.single().item.let { it.valueMs to it.count })
    }

    @Test
    fun periodListsAreComplete() {
        fill()
        val s = StatsCalculator.compute(AnalyticsRepository(sql) { start }.load(Period.year(2026, 0)))
        assertEquals(listOf(80, 80, 80), listOf(s.topArtists.size, s.topTracks.size, s.topAlbums.size))
    }

    @Test
    fun matchingIgnoresCaseAndYo() {
        assertTrue(textMatches("Звёздный путь", "ЗВЕЗДНЫЙ"))
        assertTrue(textMatches("Boss Bitch — Doja Cat", "doja boss"))
        assertFalse(textMatches("Boss Bitch", "doja"))
    }
}
