package app.yearbook.ui

import app.yearbook.analytics.Ranked
import app.yearbook.sql.queryOne
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Трек из своей истории: что о нём известно локально и сколько раз слушали. */
data class LocalTrack(
    val id: String, val name: String, val spotifyId: String, val albumId: String?, val albumName: String?, val albumImage: String?,
    val albumType: String?, val releaseDate: String?, val durationMs: Long, val explicit: Boolean,
    val artists: List<Pair<String, String>>, val plays: Int, val totalMs: Long, val firstPlayed: Long?, val lastPlayed: Long?,
)

/** Соавтор: сколько совместных треков в вашей истории прослушиваний. */
data class Collab(val id: String, val name: String, val imageUrl: String?, val tracks: Int)

data class LocalArtist(
    val id: String, val name: String, val imageUrl: String?, val spotifyId: String, val genres: List<String>,
    val plays: Int, val totalMs: Long, val firstPlayed: Long?, val topTracks: List<Ranked>, val albums: List<Ranked>, val collaborators: List<Collab>,
)

data class LocalAlbum(
    val id: String, val name: String, val imageUrl: String?, val spotifyId: String, val type: String?, val releaseDate: String?,
    val artists: List<Pair<String, String>>, val tracks: List<Ranked>,
)

private const val PLAYS = "spotify_play p WHERE p.is_deleted = 0"

suspend fun AppViewModel.localTrack(id: String): LocalTrack? = withContext(Dispatchers.Default) {
    val artists = graph.sql.query(
        "SELECT a.id, a.name FROM track_artist ta JOIN artist a ON a.id = ta.artist_id WHERE ta.track_id = ? AND ta.is_deleted = 0 ORDER BY ta.position",
        listOf(id),
    ) { it.string(0)!! to it.string(1)!! }
    graph.sql.queryOne(
        """
        SELECT t.name, t.spotify_id, t.album_id, al.name, al.image_url, al.album_type, al.release_date, t.duration_ms, t.is_explicit,
               (SELECT COUNT(*) FROM $PLAYS AND p.track_id = t.id), (SELECT COALESCE(SUM(ms_played), 0) FROM $PLAYS AND p.track_id = t.id),
               (SELECT MIN(started_at) FROM $PLAYS AND p.track_id = t.id), (SELECT MAX(started_at) FROM $PLAYS AND p.track_id = t.id)
        FROM track t LEFT JOIN album al ON al.id = t.album_id WHERE t.id = ?
        """.trimIndent(),
        listOf(id),
    ) {
        LocalTrack(
            id, it.string(0)!!, it.string(1)!!, it.string(2), it.string(3), it.string(4), it.string(5), it.string(6), it.long(7) ?: 0,
            (it.long(8) ?: 0) != 0L, artists, (it.long(9) ?: 0).toInt(), it.long(10) ?: 0, it.long(11), it.long(12),
        )
    }
}

suspend fun AppViewModel.localArtist(id: String): LocalArtist? = withContext(Dispatchers.Default) {
    val genres = graph.sql.query(
        "SELECT g.name FROM artist_genre ag JOIN genre g ON g.id = ag.genre_id WHERE ag.artist_id = ? AND ag.is_deleted = 0", listOf(id),
    ) { it.string(0)!! }
    val top = graph.sql.query(
        """
        SELECT t.id, t.name, al.image_url, SUM(p.ms_played), COUNT(*) FROM spotify_play p
        JOIN track t ON t.id = p.track_id JOIN track_artist ta ON ta.track_id = t.id AND ta.artist_id = ? AND ta.is_deleted = 0
        LEFT JOIN album al ON al.id = t.album_id
        WHERE p.is_deleted = 0 GROUP BY t.id ORDER BY COUNT(*) DESC LIMIT 15
        """.trimIndent(),
        listOf(id),
    ) { Ranked(it.string(0)!!, it.string(1)!!, it.string(2), it.long(3) ?: 0, (it.long(4) ?: 0).toInt()) }
    val albums = graph.sql.query(
        """
        SELECT al.id, al.name, al.image_url, SUM(p.ms_played), COUNT(*) FROM spotify_play p
        JOIN track t ON t.id = p.track_id JOIN track_artist ta ON ta.track_id = t.id AND ta.artist_id = ? AND ta.is_deleted = 0
        JOIN album al ON al.id = t.album_id
        WHERE p.is_deleted = 0 GROUP BY al.id ORDER BY COUNT(*) DESC LIMIT 12
        """.trimIndent(),
        listOf(id),
    ) { Ranked(it.string(0)!!, it.string(1)!!, it.string(2), it.long(3) ?: 0, (it.long(4) ?: 0).toInt()) }
    // Граф связей: артисты, с которыми у этого есть общие треки в вашей истории.
    val collabs = graph.sql.query(
        """
        SELECT o.artist_id, a.name, a.image_url, COUNT(DISTINCT o.track_id) AS n
        FROM track_artist me JOIN track_artist o ON o.track_id = me.track_id AND o.artist_id <> me.artist_id AND o.is_deleted = 0
        JOIN artist a ON a.id = o.artist_id
        WHERE me.artist_id = ? AND me.is_deleted = 0 GROUP BY o.artist_id ORDER BY n DESC LIMIT 14
        """.trimIndent(),
        listOf(id),
    ) { Collab(it.string(0)!!, it.string(1)!!, it.string(2), (it.long(3) ?: 0).toInt()) }
    graph.sql.queryOne(
        """
        SELECT a.name, a.image_url, a.spotify_id,
               (SELECT COUNT(*) FROM spotify_play p JOIN track_artist ta ON ta.track_id = p.track_id AND ta.artist_id = a.id WHERE p.is_deleted = 0),
               (SELECT COALESCE(SUM(p.ms_played), 0) FROM spotify_play p JOIN track_artist ta ON ta.track_id = p.track_id AND ta.artist_id = a.id WHERE p.is_deleted = 0),
               (SELECT MIN(p.started_at) FROM spotify_play p JOIN track_artist ta ON ta.track_id = p.track_id AND ta.artist_id = a.id WHERE p.is_deleted = 0)
        FROM artist a WHERE a.id = ?
        """.trimIndent(),
        listOf(id),
    ) {
        LocalArtist(id, it.string(0)!!, it.string(1), it.string(2)!!, genres, (it.long(3) ?: 0).toInt(), it.long(4) ?: 0, it.long(5), top, albums, collabs)
    }
}

suspend fun AppViewModel.localAlbum(id: String): LocalAlbum? = withContext(Dispatchers.Default) {
    val artists = graph.sql.query(
        """
        SELECT DISTINCT a.id, a.name FROM track t JOIN track_artist ta ON ta.track_id = t.id AND ta.position = 0 AND ta.is_deleted = 0
        JOIN artist a ON a.id = ta.artist_id WHERE t.album_id = ? LIMIT 3
        """.trimIndent(),
        listOf(id),
    ) { it.string(0)!! to it.string(1)!! }
    val tracks = graph.sql.query(
        """
        SELECT t.id, t.name, NULL, COALESCE(SUM(p.ms_played), 0), COUNT(p.id) FROM track t
        LEFT JOIN spotify_play p ON p.track_id = t.id AND p.is_deleted = 0
        WHERE t.album_id = ? AND t.is_deleted = 0 GROUP BY t.id ORDER BY COUNT(p.id) DESC
        """.trimIndent(),
        listOf(id),
    ) { Ranked(it.string(0)!!, it.string(1)!!, null, it.long(3) ?: 0, (it.long(4) ?: 0).toInt()) }
    graph.sql.queryOne("SELECT name, image_url, spotify_id, album_type, release_date FROM album WHERE id = ?", listOf(id)) {
        LocalAlbum(id, it.string(0)!!, it.string(1), it.string(2)!!, it.string(3), it.string(4), artists, tracks)
    }
}

/** Артист по имени из каталога (для перехода по участникам группы и соавторам, которых нет в истории). */
fun AppViewModel.artistIdByName(name: String): String? =
    graph.sql.queryOne("SELECT id FROM artist WHERE lower(name) = lower(?) AND is_deleted = 0", listOf(name)) { it.string(0) }

/** Где послушать или посмотреть: Spotify — если трек оттуда, остальное — поиском по названию. */
fun listenLinks(query: String, spotifyUrl: String?, deezerUrl: String?): List<Pair<String, String>> {
    fun enc(s: String) = s.encodeToByteArray().joinToString("") { b ->
        val c = b.toInt().toChar()
        if (c.isLetterOrDigit() && b >= 0) c.toString() else "%" + (b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0')
    }
    val q = enc(query)
    return listOfNotNull(
        spotifyUrl?.let { "Spotify" to it },
        "YouTube Music" to "https://music.youtube.com/search?q=$q",
        "Яндекс Музыка" to "https://music.yandex.ru/search?text=$q",
        deezerUrl?.let { "Deezer" to it },
    )
}

fun youtubeSearch(query: String): String =
    "https://www.youtube.com/results?search_query=" + query.encodeToByteArray().joinToString("") { b ->
        val c = b.toInt().toChar()
        if (c.isLetterOrDigit() && b >= 0) c.toString() else "%" + (b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0')
    }
