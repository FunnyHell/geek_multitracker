package app.yearbook.collector.spotify

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.core.Ids
import app.yearbook.domain.GenreDomain
import app.yearbook.domain.PlaybackContextType
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncWriter
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

data class SpotifyArtistRef(val id: String, val name: String)
data class SpotifyAlbum(val id: String, val name: String, val type: String?, val releaseDate: String?, val imageUrl: String?)
data class SpotifyTrack(
    val id: String, val name: String, val durationMs: Long, val explicit: Boolean, val isrc: String?,
    val album: SpotifyAlbum?, val artists: List<SpotifyArtistRef>,
)
data class RecentPlay(val track: SpotifyTrack, val playedAtMs: Long, val contextUri: String?, val contextType: String?)
data class NowPlaying(val track: SpotifyTrack?, val isPlaying: Boolean, val progressMs: Long, val contextUri: String?, val contextType: String?)
data class SpotifyArtistDetails(val id: String, val name: String, val imageUrl: String?, val genres: List<String>)

interface SpotifyApi {
    suspend fun me(): Pair<String, String>
    /** До 50 последних прослушиваний после [afterMs] (по возрастанию времени). */
    suspend fun recentlyPlayed(afterMs: Long?): List<RecentPlay>
    suspend fun currentlyPlaying(): NowPlaying?
    suspend fun artist(id: String): SpotifyArtistDetails
    suspend fun playlistName(id: String): String?
    /** Полные данные трека по id и по названию; null — не нашлось. Нужны только для истории из выгрузки. */
    suspend fun track(id: String): SpotifyTrack? = null
    suspend fun findTrack(title: String, artist: String): SpotifyTrack? = null
}

/** Заголовок окна десктопного Spotify: «Артист - Трек» при воспроизведении, «Spotify…» на паузе. */
object SpotifyWindowTitle {
    sealed interface State {
        data object Paused : State
        data class Playing(val artist: String, val track: String) : State
    }

    private val idle = Regex("""(?i)^spotify( premium| free)?$""")

    fun parse(title: String?): State {
        val t = title?.trim().orEmpty()
        if (t.isEmpty() || idle.matches(t) || t.equals("Advertisement", true)) return State.Paused
        val i = t.indexOf(" - ")
        return if (i <= 0) State.Paused else State.Playing(t.substring(0, i), t.substring(i + 3))
    }
}

/**
 * Длительность прослушивания по recently-played: API отдаёт только момент played_at (конец воспроизведения),
 * поэтому начало = max(played_at − длительность трека, played_at предыдущего) — пропуски и перемотка
 * не дают «наложения» треков друг на друга.
 */
object SpotifyTiming {
    data class Timed(val play: RecentPlay, val startedAt: Long, val msPlayed: Long)

    fun assign(sortedPlays: List<RecentPlay>, previousPlayedAt: Long?): List<Timed> {
        var prev = previousPlayedAt
        return sortedPlays.map { p ->
            val start = maxOf(p.playedAtMs - p.track.durationMs, prev ?: Long.MIN_VALUE)
            prev = p.playedAtMs
            Timed(p, start, (p.playedAtMs - start).coerceAtLeast(0))
        }
    }
}

class SpotifyCollector(
    private val api: SpotifyApi,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
    private val artistsPerRun: Int = 10,
    private val stubsPerRun: Int = 40,
) : ActivityCollector {

    override val id = "spotify"
    override val kind = CollectorKind.CLOUD_POLL

    private var account: Pair<String, String>? = null
    private val writer: SyncWriter get() = ingest.writerForCollectors
    private val history by lazy { SpotifyHistory(sql, writer, ingest::utcOffset, nowMs) }

    override fun leaseScopes() = listOfNotNull(account?.let { "spotify:${it.first}" })

    /** recently-played хранит 50 треков (~2,5 ч музыки): часа хватает с запасом. */
    override fun interval(state: HostState): Duration = if (state.onBattery) 60.minutes else 30.minutes

    private suspend fun accountId(): String {
        val a = account ?: api.me().also { account = it }
        val id = Ids.account("SPOTIFY", a.first)
        if (sql.queryOne("SELECT 1 FROM integration_account WHERE id = ?", listOf(id)) { 1 } == null) {
            writer.write {
                upsert("integration_account", mapOf("id" to id, "provider" to "SPOTIFY", "external_user_id" to a.first, "display_name" to a.second))
            }
        }
        return id
    }

    override suspend fun collect() {
        val accountId = accountId()
        val cursorKey = "spotify_after:$accountId"
        val after = sql.queryOne("SELECT CAST(value AS INTEGER) FROM local_state WHERE key = ?", listOf(cursorKey)) { it.long(0) }
        val plays = api.recentlyPlayed(after).sortedBy { it.playedAtMs }
        if (plays.isNotEmpty()) {
            for (t in SpotifyTiming.assign(plays, after)) recordConfirmed(accountId, t)
            sql.execute(
                "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
                listOf(cursorKey, plays.last().playedAtMs.toString()),
            )
        }
        completeExported()
        enrichArtists()
    }

    /** История из выгрузки знает только названия: добираем обложки, альбомы и исполнителей. */
    private suspend fun completeExported() {
        for (p in history.pending(stubsPerRun)) {
            val full = try {
                (if (p.spotifyId != null) api.track(p.spotifyId) else null) ?: api.findTrack(p.title, p.artist)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: app.yearbook.collector.RateLimitedException) {
                throw e
            } catch (_: Exception) {
                return // поиск может быть закрыт для приложения; на саму историю это не влияет, повторим в следующий раз
            }
            if (full == null) history.missed(p) else history.resolved(p, upsertTrack(full, refresh = true))
        }
    }

    private suspend fun recordConfirmed(accountId: String, t: SpotifyTiming.Timed) {
        val trackId = upsertTrack(t.play.track)
        val contextId = upsertContext(t.play.contextUri, t.play.contextType)
        val playId = Ids.spotifyPlay(accountId, t.play.playedAtMs)
        val tolerance = 2 * 60_000L
        val provisional = sql.query(
            "SELECT id FROM spotify_play WHERE is_provisional = 1 AND is_deleted = 0 AND account_id = ? AND track_id = ? " +
                "AND started_at BETWEEN ? AND ?",
            listOf(accountId, trackId, t.startedAt - tolerance, t.play.playedAtMs + tolerance),
        ) { it.string(0)!! }
        writer.write {
            upsert(
                "spotify_play",
                mapOf(
                    "id" to playId, "account_id" to accountId, "track_id" to trackId, "context_id" to contextId,
                    "started_at" to t.startedAt, "played_at" to t.play.playedAtMs, "ms_played" to t.msPlayed,
                    "utc_offset_min" to ingest.utcOffset(t.startedAt), "source" to "RECENTLY_PLAYED", "is_provisional" to 0L,
                ),
            )
            provisional.forEach { softDelete("spotify_play", it) }
        }
    }

    // ---------- Живое определение на десктопе ----------

    @kotlin.concurrent.Volatile
    private var live: LivePlay? = null

    /** Что звучит в Spotify на этом ПК прямо сейчас: (исполнитель, трек); на паузе — null. */
    val playing: Pair<String, String>? get() = live?.takeIf { it.resumedAt != null }?.let { it.artist to it.track }

    private class LivePlay(val playId: String, val trackId: String, val artist: String, val track: String, var startedAt: Long, var accumulatedMs: Long, var resumedAt: Long?)

    /**
     * Вызывается демоном при смене заголовка окна Spotify. Запрос к API — только при смене трека,
     * пауза/продолжение обрабатываются локально.
     */
    suspend fun onWindowTitle(title: String?) {
        val now = nowMs()
        val state = SpotifyWindowTitle.parse(title)
        val cur = live
        if (state is SpotifyWindowTitle.State.Playing && cur != null && cur.artist == state.artist && cur.track == state.track) {
            if (cur.resumedAt == null) cur.resumedAt = now
            return
        }
        if (cur != null) {
            cur.resumedAt?.let { cur.accumulatedMs += now - it }
            cur.resumedAt = null
            updateLive(cur)
            if (state is SpotifyWindowTitle.State.Paused) return
            live = null
        }
        if (state !is SpotifyWindowTitle.State.Playing) return
        val np = api.currentlyPlaying() ?: return
        val track = np.track ?: return
        val accountId = accountId()
        val trackId = upsertTrack(track)
        val contextId = upsertContext(np.contextUri, np.contextType)
        val start = now - np.progressMs.coerceIn(0, 60_000)
        val playId = Ids.v7(start)
        writer.write {
            upsert(
                "spotify_play",
                mapOf(
                    "id" to playId, "account_id" to accountId, "track_id" to trackId, "context_id" to contextId,
                    "started_at" to start, "played_at" to now, "ms_played" to 0L, "utc_offset_min" to ingest.utcOffset(start),
                    "source" to "LIVE", "is_provisional" to 1L,
                ),
            )
        }
        live = LivePlay(playId, trackId, state.artist, state.track, start, now - start, now)
    }

    private fun updateLive(l: LivePlay) {
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("spotify_play")!!, l.playId) ?: return
        if (row["is_deleted"] == 1L) return
        writer.write {
            upsert("spotify_play", LinkedHashMap(row).apply { put("ms_played", l.accumulatedMs); put("played_at", nowMs()) })
        }
    }

    // ---------- Каталог ----------

    private fun upsertTrack(t: SpotifyTrack, refresh: Boolean = false): String {
        val trackId = Ids.spotify("track", t.id)
        if (!refresh && sql.queryOne("SELECT 1 FROM track WHERE id = ?", listOf(trackId)) { 1 } != null) return trackId
        writer.write {
            val albumId = t.album?.let { a ->
                Ids.spotify("album", a.id).also { id ->
                    upsert("album", mapOf("id" to id, "spotify_id" to a.id, "name" to a.name, "album_type" to a.type, "release_date" to a.releaseDate, "image_url" to a.imageUrl))
                }
            }
            upsert(
                "track",
                mapOf("id" to trackId, "spotify_id" to t.id, "name" to t.name, "album_id" to albumId, "duration_ms" to t.durationMs, "is_explicit" to t.explicit, "isrc" to t.isrc),
            )
            t.artists.forEachIndexed { i, a ->
                val artistId = Ids.spotify("artist", a.id)
                if (sql.queryOne("SELECT 1 FROM artist WHERE id = ?", listOf(artistId)) { 1 } == null) {
                    upsert("artist", mapOf("id" to artistId, "spotify_id" to a.id, "name" to a.name))
                }
                upsert("track_artist", mapOf("id" to Ids.link("track-artist", trackId, artistId), "track_id" to trackId, "artist_id" to artistId, "position" to i.toLong()))
            }
        }
        return trackId
    }

    private suspend fun upsertContext(uri: String?, type: String?): String? {
        if (uri == null) return null
        val id = Ids.playbackContext(uri)
        if (sql.queryOne("SELECT 1 FROM playback_context WHERE id = ?", listOf(id)) { 1 } != null) return id
        val contextType = when (type?.lowercase()) {
            "playlist" -> PlaybackContextType.PLAYLIST
            "album" -> PlaybackContextType.ALBUM
            "artist" -> PlaybackContextType.ARTIST
            "show" -> PlaybackContextType.SHOW
            "collection" -> PlaybackContextType.COLLECTION
            else -> if (uri.contains(":station:") || uri.contains("radio")) PlaybackContextType.RADIO else PlaybackContextType.UNKNOWN
        }
        val name = if (contextType == PlaybackContextType.PLAYLIST) {
            runCatching { api.playlistName(uri.substringAfterLast(':')) }.getOrNull()
        } else null
        writer.write { upsert("playback_context", mapOf("id" to id, "type" to contextType.name, "spotify_uri" to uri, "name" to name)) }
        return id
    }

    /** Жанры есть только у полного объекта артиста; пакетный GET /artists удалён, поэтому по одному и с лимитом. */
    private suspend fun enrichArtists() {
        val pending = sql.query(
            "SELECT id, spotify_id FROM artist WHERE genres_fetched_at IS NULL AND is_deleted = 0 LIMIT ?",
            listOf(artistsPerRun.toLong()),
        ) { it.string(0)!! to it.string(1)!! }
        for ((artistId, spotifyId) in pending) {
            val d = api.artist(spotifyId)
            val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("artist")!!, artistId) ?: continue
            writer.write {
                upsert("artist", LinkedHashMap(row).apply { put("image_url", d.imageUrl ?: row["image_url"]); put("genres_fetched_at", nowMs()) })
                for (g in d.genres) {
                    val genreId = with(ingest) { genreUpsert(GenreDomain.MUSIC, g) }
                    upsert("artist_genre", mapOf("id" to Ids.link("artist-genre", artistId, genreId), "artist_id" to artistId, "genre_id" to genreId))
                }
            }
        }
    }
}
