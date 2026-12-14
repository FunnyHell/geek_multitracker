package app.yearbook.collector.music

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.core.Ids
import app.yearbook.domain.GenreDomain
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sync.SyncWriter
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Артист, которому ищем жанр. */
data class GenreQuery(val name: String, val spotifyId: String?, val isrcs: List<String>)

/**
 * Жанры артистов из открытых каталогов: Spotify их приложениям больше не отдаёт, а у треков YouTube Music их не было никогда.
 * Сначала те, кого слушали дольше. Жанр считается по первому исполнителю трека, поэтому приглашённых не ищем.
 * Ненайденные повторно не спрашиваются до перезапуска, а ответы каталогов лежат в кэше месяц.
 */
class MusicGenreCollector(
    private val sql: SqlPort,
    private val writer: SyncWriter,
    private val ingest: Ingest,
    private val genres: suspend (GenreQuery) -> List<String>,
    private val perRun: Int = 10,
) : ActivityCollector {
    override val id = "music-genres"
    override val kind = CollectorKind.CLOUD_POLL
    /** Хватит одного устройства: жанры приедут на остальные с синхронизацией. */
    override fun leaseScopes() = listOf("music-genres")
    private val misses = HashSet<String>()

    override fun interval(state: HostState): Duration = if (state.gameRunning || state.onBattery) 30.minutes else 5.minutes

    override suspend fun collect() {
        val pending = sql.query(
            """
            SELECT a.id, a.name, a.spotify_id FROM music_play p
            JOIN track_artist ta ON ta.track_id = p.track_id AND ta.position = 0 AND ta.is_deleted = 0
            JOIN artist a ON a.id = ta.artist_id
            WHERE a.is_deleted = 0 AND NOT EXISTS (SELECT 1 FROM artist_genre g WHERE g.artist_id = a.id AND g.is_deleted = 0)
            GROUP BY a.id ORDER BY SUM(p.ms_played) DESC LIMIT ?
            """.trimIndent(),
            listOf((perRun + misses.size).toLong()),
        ) { Triple(it.string(0)!!, it.string(1)!!, it.string(2)) }.filter { it.first !in misses }.take(perRun)
        for ((artistId, name, spotifyId) in pending) {
            val isrcs = sql.query(
                "SELECT DISTINCT t.isrc FROM track t JOIN track_artist ta ON ta.track_id = t.id WHERE ta.artist_id = ? AND ta.position = 0 AND t.isrc IS NOT NULL LIMIT 4",
                listOf(artistId),
            ) { it.string(0)!! }
            val found = try {
                genres(GenreQuery(name, spotifyId?.takeIf { ':' !in it }, isrcs))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return // нет сети или каталог просит подождать — продолжим в следующий раз
            }
            if (found.isEmpty()) { misses += artistId; continue }
            writer.write {
                for (g in found) {
                    val genreId = with(ingest) { genreUpsert(GenreDomain.MUSIC, g) }
                    upsert("artist_genre", mapOf("id" to Ids.link("artist-genre", artistId, genreId), "artist_id" to artistId, "genre_id" to genreId))
                }
            }
        }
    }
}
