package app.yearbook.collector.spotify

import app.yearbook.collector.youtube.TitleReader
import app.yearbook.collector.youtube.YtMusicMatcher.Companion.DEEZER
import app.yearbook.core.Ids
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncSchema
import app.yearbook.sync.SyncWriter
import kotlinx.serialization.json.Json

/** Прослушивание из выгрузки: [endedAt] — конец, [spotifyId] и [album] есть только в расширенной истории. */
data class ExportedPlay(val endedAt: Long, val msPlayed: Long, val title: String, val artist: String, val album: String? = null, val spotifyId: String? = null)

/**
 * Файлы выгрузки данных Spotify (spotify.com/account/privacy). Два вида:
 * - данные аккаунта, `StreamingHistory_music_0.json`: последний год, время с точностью до минуты, только названия;
 * - расширенная история, `Streaming_History_Audio_2024_0.json`: за всё время, со ссылками на треки.
 * Подкасты и всё короче 30 секунд пропускаются: такое Spotify и сам не считает прослушиванием.
 */
object SpotifyExport {
    const val MIN_PLAY_MS = 30_000L
    private val MINUTE = Regex("""^(\d{4}-\d{2}-\d{2})[ T](\d{2}:\d{2})$""")

    fun looksLike(text: String): Boolean = text.take(4000).let { "\"msPlayed\"" in it || "\"ms_played\"" in it }

    fun parse(json: String): List<ExportedPlay> = Json.parseToJsonElement(json).list.mapNotNull { e ->
        val ms = e["msPlayed"].long ?: e["ms_played"].long ?: return@mapNotNull null
        val title = (e["trackName"].str ?: e["master_metadata_track_name"].str)?.ifBlank { null } ?: return@mapNotNull null
        val artist = (e["artistName"].str ?: e["master_metadata_album_artist_name"].str)?.ifBlank { null } ?: return@mapNotNull null
        val end = time(e["endTime"].str ?: e["ts"].str ?: return@mapNotNull null) ?: return@mapNotNull null
        if (ms < MIN_PLAY_MS || title == "Unknown Track") return@mapNotNull null
        ExportedPlay(
            end, ms, title, artist, e["master_metadata_album_album_name"].str?.ifBlank { null },
            e["spotify_track_uri"].str?.takeIf { it.startsWith("spotify:track:") }?.substringAfterLast(':'),
        )
    }

    /** Время в выгрузке — UTC: «2026-01-31 12:34» или «2026-01-31T12:34:56Z». */
    private fun time(s: String): Long? {
        val iso = MINUTE.find(s)?.let { "${it.groupValues[1]}T${it.groupValues[2]}:00Z" } ?: s
        return runCatching { SpotifyWebApi.parseIso(iso) }.getOrNull()
    }
}

/**
 * Запись истории из выгрузки. Треков и исполнителей, которых ещё нет в базе, выгрузка описывает только названием —
 * для них заводятся заготовки (`spotify_id` начинается с [STUB]); обложки, жанры и настоящие id потом добирает [SpotifyCollector].
 */
class SpotifyHistory(private val sql: SqlPort, private val writer: SyncWriter, private val utcOffset: (Long) -> Long, private val nowMs: () -> Long) {

    data class Result(val added: Int, val known: Int, val from: Long?, val to: Long?)

    private class Known(val endedAt: Long, var used: Boolean = false)

    /** Повторный импорт и пересечение с тем, что уже собрано, дублей не создают. */
    fun import(plays: List<ExportedPlay>): Result {
        val sorted = plays.distinct().sortedBy { it.endedAt }
        if (sorted.isEmpty()) return Result(0, 0, null, null)
        val existing = HashMap<String, MutableList<Known>>()
        sql.query(
            """
            SELECT p.played_at, t.name, a.name FROM spotify_play p JOIN track t ON t.id = p.track_id
            JOIN track_artist ta ON ta.track_id = t.id AND ta.is_deleted = 0 JOIN artist a ON a.id = ta.artist_id
            WHERE p.is_deleted = 0 AND p.played_at BETWEEN ? AND ?
            """.trimIndent(),
            listOf(sorted.first().endedAt - TOLERANCE_MS, sorted.last().endedAt + TOLERANCE_MS),
        ) { Triple(it.long(0)!!, it.string(1)!!, it.string(2)!!) }.forEach { (at, t, a) -> existing.getOrPut(key(t, a)) { ArrayList() } += Known(at) }
        val fresh = sorted.filter { p ->
            val twin = existing[key(p.title, p.artist)]?.filter { !it.used && kotlin.math.abs(it.endedAt - p.endedAt) <= TOLERANCE_MS }?.minByOrNull { kotlin.math.abs(it.endedAt - p.endedAt) }
            twin?.used = true
            twin == null
        }
        val account = account()
        val tracks = Catalog()
        val longest = fresh.groupBy { key(it.title, it.artist) }.mapValues { (_, l) -> l.maxOf { it.msPlayed } }
        for (batch in fresh.chunked(BATCH)) writer.write {
            for (p in batch) {
                val track = tracks.find(this, p, longest.getValue(key(p.title, p.artist)))
                val start = p.endedAt - p.msPlayed
                upsert(
                    "spotify_play",
                    mapOf(
                        "id" to Ids.v5("play-export:$account:${p.endedAt}:${key(p.title, p.artist)}:${p.msPlayed}"), "account_id" to account, "track_id" to track,
                        "started_at" to start, "played_at" to p.endedAt, "ms_played" to p.msPlayed, "utc_offset_min" to utcOffset(start),
                        "source" to "EXPORT", "is_provisional" to 0L,
                    ),
                )
            }
        }
        return Result(fresh.size, sorted.size - fresh.size, sorted.first().endedAt, sorted.last().endedAt)
    }

    private fun account(): String = sql.queryOne("SELECT id FROM integration_account WHERE provider = 'SPOTIFY' AND is_deleted = 0 ORDER BY updated_at DESC LIMIT 1") { it.string(0)!! }
        ?: Ids.account("SPOTIFY", "export").also {
            writer.write { upsert("integration_account", mapOf("id" to it, "provider" to "SPOTIFY", "external_user_id" to "export", "display_name" to "Выгрузка Spotify")) }
        }

    /** Свои треки и исполнители по названию. Работает внутри транзакции импорта. */
    private inner class Catalog {
        private val ids = HashSet<String>()
        private val byName = HashMap<String, Pair<String, Boolean>>()   // ключ → id и «настоящий ли он из Spotify»
        private val artists = HashMap<String, Pair<String, Boolean>>()
        private val albums = HashSet<String>()

        init {
            sql.query("SELECT id, name, spotify_id FROM artist WHERE is_deleted = 0") { Triple(it.string(0)!!, it.string(1)!!, it.string(2)!!) }
                .forEach { (id, name, sid) -> artists.keep(TitleReader.key(name), id, !sid.startsWith(DEEZER)) }
            sql.query(
                "SELECT t.id, t.name, t.spotify_id, a.name FROM track t JOIN track_artist ta ON ta.track_id = t.id AND ta.is_deleted = 0 JOIN artist a ON a.id = ta.artist_id WHERE t.is_deleted = 0",
            ) { listOf(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3)!!) }
                .forEach { (id, name, sid, artist) -> ids += id; byName.keep(key(name, artist), id, !sid.startsWith(DEEZER)) }
        }

        private fun HashMap<String, Pair<String, Boolean>>.keep(key: String, id: String, real: Boolean) {
            if (this[key]?.second != true) this[key] = id to real
        }

        fun find(w: SyncWriter.WriteScope, p: ExportedPlay, longestMs: Long): String {
            val name = key(p.title, p.artist)
            val own = p.spotifyId?.let { Ids.spotify("track", it) }
            if (own != null && own in ids) return own
            val same = byName[name]
            if (same != null && (same.second || own == null)) return same.first
            val sid = p.spotifyId ?: "$STUB$name"
            val id = own ?: Ids.spotify("track", sid)
            val artist = artists[TitleReader.key(p.artist)]?.first ?: "$STUB${TitleReader.key(p.artist)}".let { s ->
                Ids.spotify("artist", s).also {
                    // genres_fetched_at заполнен: у заготовки нет id, по которому Spotify отдаст жанры.
                    w.upsert("artist", mapOf("id" to it, "spotify_id" to s, "name" to p.artist, "genres_fetched_at" to nowMs()))
                    artists[TitleReader.key(p.artist)] = it to false
                }
            }
            val album = p.album?.let { title ->
                val s = "$STUB${key(title, p.artist)}"
                Ids.spotify("album", s).also { if (albums.add(it)) w.upsert("album", mapOf("id" to it, "spotify_id" to s, "name" to title)) }
            }
            w.upsert("track", mapOf("id" to id, "spotify_id" to sid, "name" to p.title, "album_id" to album, "duration_ms" to longestMs))
            w.upsert("track_artist", mapOf("id" to Ids.link("track-artist", id, artist), "track_id" to id, "artist_id" to artist, "position" to 0L))
            // Тот же трек был известен только по названию — теперь у него есть настоящий id.
            if (same != null) w.moveTrack(same.first, id)
            ids += id; byName[name] = id to (own != null)
            return id
        }
    }

    // ---------- Заготовки → настоящие записи ----------

    /** Трек, описанный выгрузкой не полностью; [spotifyId] = null — известны только названия. */
    data class Pending(val trackId: String, val spotifyId: String?, val title: String, val artist: String)

    /** Сначала то, что слушали чаще: у него обложка и жанры нужнее. */
    fun pending(limit: Int): List<Pending> = sql.query(
        """
        SELECT t.id, t.spotify_id, t.name, a.name FROM track t
        JOIN track_artist ta ON ta.track_id = t.id AND ta.is_deleted = 0 JOIN artist a ON a.id = ta.artist_id
        LEFT JOIN album al ON al.id = t.album_id
        WHERE t.is_deleted = 0 AND (t.spotify_id LIKE '$STUB%' OR a.spotify_id LIKE '$STUB%' OR al.spotify_id LIKE '$STUB%')
          AND NOT EXISTS (SELECT 1 FROM local_state s WHERE s.key = '$MISSED' || t.id)
        GROUP BY t.id ORDER BY (SELECT COUNT(*) FROM spotify_play p WHERE p.track_id = t.id AND p.is_deleted = 0) DESC LIMIT ?
        """.trimIndent(),
        listOf(limit.toLong()),
    ) { Pending(it.string(0)!!, it.string(1)!!.takeIf { s -> !s.startsWith(DEEZER) }, it.string(2)!!, it.string(3)!!) }

    /** В Spotify не нашлось: больше не спрашивать. */
    fun missed(p: Pending) {
        sql.execute("INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", listOf(MISSED + p.trackId, nowMs().toString()))
    }

    /** Полные данные уже записаны под [realId]: заготовки трека, исполнителей и альбома больше не нужны. */
    fun resolved(p: Pending, realId: String) = writer.write {
        val stubs = sql.query(
            "SELECT DISTINCT a.id, a.name FROM track_artist ta JOIN artist a ON a.id = ta.artist_id WHERE ta.track_id IN (?, ?) AND ta.is_deleted = 0 AND a.spotify_id LIKE '$STUB%'",
            listOf(p.trackId, realId),
        ) { it.string(0)!! to it.string(1)!! }
        val real = sql.query(
            "SELECT a.id, a.name FROM track_artist ta JOIN artist a ON a.id = ta.artist_id WHERE ta.track_id = ? AND ta.is_deleted = 0 AND a.spotify_id NOT LIKE '$DEEZER%'", listOf(realId),
        ) { TitleReader.key(it.string(1)!!) to it.string(0)!! }.toMap()
        if (p.trackId != realId) moveTrack(p.trackId, realId)
        for ((stub, name) in stubs) {
            val to = real[TitleReader.key(name)]
            for ((link, track, position) in sql.query("SELECT id, track_id, position FROM track_artist WHERE artist_id = ? AND is_deleted = 0", listOf(stub)) { Triple(it.string(0)!!, it.string(1)!!, it.long(2) ?: 0) }) {
                if (to == null && track != realId) continue
                softDelete("track_artist", link)
                if (to != null && track != realId) upsert("track_artist", mapOf("id" to Ids.link("track-artist", track, to), "track_id" to track, "artist_id" to to, "position" to position))
            }
            if (to != null) softDelete("artist", stub)
        }
    }

    /** Прослушивания обоих сервисов переходят к [to], запись [from] убирается. */
    private fun SyncWriter.WriteScope.moveTrack(from: String, to: String) {
        for (table in listOf("spotify_play", "yt_match")) for (id in sql.query("SELECT id FROM $table WHERE track_id = ?", listOf(from)) { it.string(0)!! }) {
            upsert(table, LinkedHashMap(SyncWriter.readRow(sql, SyncSchema.table(table)!!, id)!!).apply { put("track_id", to) })
        }
        sql.query("SELECT id FROM track_artist WHERE track_id = ? AND is_deleted = 0", listOf(from)) { it.string(0)!! }.forEach { softDelete("track_artist", it) }
        softDelete("track", from)
    }

    private fun key(title: String, artist: String) = TitleReader.key(TitleReader.clean(title)) + "|" + TitleReader.key(artist)

    companion object {
        /** Начало `spotify_id` у заготовок. Часть семейства [DEEZER] — «не из Spotify», поэтому ссылок на Spotify у них нет. */
        const val STUB = "deezer:name:"
        private const val MISSED = "spotify_export_missed:"
        private const val TOLERANCE_MS = 2 * 60_000L
        private const val BATCH = 500
    }
}
