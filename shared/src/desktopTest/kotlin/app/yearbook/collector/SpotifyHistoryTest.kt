package app.yearbook.collector

import app.yearbook.collector.spotify.*
import app.yearbook.core.FixedOffsetClock
import app.yearbook.ingest.Ingest
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SpotifyHistoryTest {
    private val now = SpotifyWebApi.parseIso("2026-12-14T12:00:00Z")
    private val sql = JdbcSqlPort.withSchema()
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
    private val ingest = Ingest(sql, writer, FixedOffsetClock(180) { now })
    private val history = SpotifyHistory(sql, writer, ingest::utcOffset) { now }
    private fun count(q: String) = sql.query(q) { it.long(0)!! }.first()
    private fun strings(q: String) = sql.query(q) { it.string(0) }

    private val account = """[
        {"endTime":"2026-03-01 10:03","artistName":"Doja Cat","trackName":"Boss Bitch","msPlayed":134000},
        {"endTime":"2026-03-01 10:06","artistName":"Doja Cat","trackName":"Boss Bitch","msPlayed":134000},
        {"endTime":"2026-03-01 10:06","artistName":"Doja Cat","trackName":"Skipped","msPlayed":4000},
        {"endTime":"2026-03-01 10:10","artistName":"Кино","trackName":"Звезда по имени Солнце","msPlayed":225000},
        {"endTime":"2026-03-01 10:15","podcastName":"Подкаст","episodeName":"Выпуск","msPlayed":900000}]"""

    private val extended = """[
        {"ts":"2026-03-01T10:03:21Z","ms_played":134000,"master_metadata_track_name":"Boss Bitch","master_metadata_album_artist_name":"Doja Cat",
         "master_metadata_album_album_name":"Birds of Prey","spotify_track_uri":"spotify:track:boss","ip_addr":"1.2.3.4"},
        {"ts":"2024-05-01T10:03:21Z","ms_played":130000,"master_metadata_track_name":"Boss Bitch","master_metadata_album_artist_name":"Doja Cat",
         "master_metadata_album_album_name":"Birds of Prey","spotify_track_uri":"spotify:track:boss"},
        {"ts":"2024-05-01T11:00:00Z","ms_played":900000,"master_metadata_track_name":null,"master_metadata_album_artist_name":null,"episode_name":"Выпуск"}]"""

    private val boss = SpotifyTrack("boss", "Boss Bitch", 134_240, true, "USAT1", SpotifyAlbum("bop", "Birds of Prey", "album", "2020", "cover"), listOf(SpotifyArtistRef("doja", "Doja Cat")))

    private inner class Api : SpotifyApi {
        var recent = emptyList<RecentPlay>()
        var closed = false
        override suspend fun me() = "user" to "User"
        override suspend fun recentlyPlayed(afterMs: Long?) = recent.filter { afterMs == null || it.playedAtMs > afterMs }
        override suspend fun currentlyPlaying() = null
        override suspend fun artist(id: String) = SpotifyArtistDetails(id, "Doja Cat", "face", listOf("pop"))
        override suspend fun playlistName(id: String) = null
        override suspend fun track(id: String) = if (closed) throw AuthRequiredException("403") else boss.takeIf { it.id == id }
        override suspend fun findTrack(title: String, artist: String) = if (closed) throw AuthRequiredException("403") else boss.takeIf { title == "Boss Bitch" }
    }

    @Test
    fun bothFormatsAreParsed() {
        assertTrue(SpotifyExport.looksLike(account) && SpotifyExport.looksLike(extended))
        val a = SpotifyExport.parse(account)
        assertEquals(listOf("Boss Bitch", "Boss Bitch", "Звезда по имени Солнце"), a.map { it.title })
        assertEquals(SpotifyWebApi.parseIso("2026-03-01T10:03:00Z"), a[0].endedAt)
        val e = SpotifyExport.parse(extended)
        assertEquals(listOf("boss", "boss"), e.map { it.spotifyId })
        assertEquals("Birds of Prey", e[0].album)
    }

    @Test
    fun repeatedAndOverlappingImportMakesNoDuplicates() {
        assertEquals(3, history.import(SpotifyExport.parse(account)).added)
        assertEquals(0 to 3, history.import(SpotifyExport.parse(account)).let { it.added to it.known })
        // Расширенная история: одно прослушивание уже есть, второе — из 2024 года; трек получает настоящий id.
        assertEquals(1 to 1, history.import(SpotifyExport.parse(extended)).let { it.added to it.known })
        assertEquals(4L, count("SELECT COUNT(*) FROM music_play"))
        assertEquals(listOf<String?>("boss"), strings("SELECT DISTINCT t.spotify_id FROM music_play p JOIN track t ON t.id = p.track_id WHERE t.name = 'Boss Bitch'"))
        assertEquals(1L, count("SELECT COUNT(*) FROM track WHERE name = 'Boss Bitch' AND is_deleted = 0"))
    }

    @Test
    fun alreadyCollectedPlaysAreRecognised() = runBlocking {
        val api = Api().apply { recent = listOf(RecentPlay(boss, SpotifyWebApi.parseIso("2026-03-01T10:03:40Z"), null, null)) }
        SpotifyCollector(api, ingest, sql, { now }).collect()
        val r = history.import(SpotifyExport.parse(account))
        assertEquals(2 to 1, r.added to r.known)
        assertEquals(1L, count("SELECT COUNT(DISTINCT track_id) FROM music_play p JOIN track t ON t.id = p.track_id WHERE t.name = 'Boss Bitch'"))
    }

    @Test
    fun stubsAreCompletedFromSpotify() = runBlocking {
        history.import(SpotifyExport.parse(account))
        val api = Api()
        val c = SpotifyCollector(api, ingest, sql, { now })
        api.closed = true
        c.collect() // поиск закрыт: история на месте, ошибки входа нет
        assertEquals(3L, count("SELECT COUNT(*) FROM music_play"))
        api.closed = false
        c.collect()
        assertEquals(listOf<String?>("cover"), strings("SELECT DISTINCT al.image_url FROM music_play p JOIN track t ON t.id = p.track_id JOIN album al ON al.id = t.album_id WHERE t.name = 'Boss Bitch'"))
        assertEquals(listOf<String?>("doja"), strings("SELECT spotify_id FROM artist WHERE name = 'Doja Cat' AND is_deleted = 0"))
        assertEquals(listOf<String?>("pop"), strings("SELECT g.name FROM artist_genre ag JOIN genre g ON g.id = ag.genre_id"))
        // «Кино» в Spotify не нашлось: прослушивание осталось, повторно не спрашиваем.
        assertEquals(emptyList(), history.pending(10))
        assertEquals(1L, count("SELECT COUNT(*) FROM music_play p JOIN track t ON t.id = p.track_id WHERE t.name LIKE 'Звезда%'"))
        assertEquals(3L, count("SELECT COUNT(*) FROM music_play"))
    }
}
