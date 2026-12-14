package app.yearbook.collector.youtube

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.collector.music.MusicCatalog
import app.yearbook.core.Ids
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncSchema
import app.yearbook.sync.SyncWriter
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/** Название из YouTube Music, которое ещё не связано с треком (или связано — для страницы трека). */
data class YtMusicTitle(val title: String, val channel: String, val plays: Int, val totalMs: Long)

/**
 * Связывает прослушивания YouTube Music с треками: сначала со своей историей (Spotify), потом с каталогом Deezer.
 * Результат — таблица `yt_match`; сами записи `yt_watch` не меняются, поэтому ошибку всегда можно исправить.
 * Треки, которых нет в Spotify, в базе заводятся с `spotify_id = "deezer:<id>"`; если такой же трек позже придёт
 * из Spotify (тот же ISRC или исполнитель и название), [regroup] сводит их в один.
 */
class YtMusicMatcher(
    private val sql: SqlPort,
    private val writer: SyncWriter,
    private val catalog: suspend (String) -> List<TrackCandidate>,
    private val contributors: suspend (Long) -> MusicCatalog.DeezerTrack?,
    private val nowMs: () -> Long,
    /** Сопоставления, пришедшие с другого устройства до обновления приложения. */
    private val replay: () -> Unit = {},
) : ActivityCollector {
    override val id = "ytmusic"
    override val kind = CollectorKind.CLOUD_POLL
    override fun leaseScopes() = listOf("ytmusic")
    override fun interval(state: HostState): Duration = if (state.onBattery) 60.minutes else 5.minutes

    override suspend fun collect() {
        replay()
        regroup()
        for ((title, channel) in pending(BATCH)) {
            matchOne(title, channel)
            delay(PAUSE_MS) // Deezer: не больше 50 запросов за 5 секунд
        }
    }

    /** Новые названия; нераспознанные — после нового прослушивания (уточняется длина) и раз в месяц (каталог пополняется). */
    private fun pending(limit: Int): List<Pair<String, String>> = sql.query(
        """
        SELECT w.title, COALESCE(w.channel, '') FROM yt_watch w
        LEFT JOIN yt_match m ON m.title = w.title AND m.channel = COALESCE(w.channel, '')
        WHERE w.is_deleted = 0 AND w.source = 'YTM'
          AND (m.id IS NULL OR (m.state IN ('NONE', 'UNSURE') AND (m.checked_at < ? OR m.checked_at < w.created_at)))
        GROUP BY w.title, COALESCE(w.channel, '') ORDER BY MAX(w.watched_at) DESC LIMIT ?
        """.trimIndent(),
        listOf(nowMs() - RETRY_MS, limit.toLong()),
    ) { it.string(0)!! to it.string(1)!! }

    private suspend fun matchOne(title: String, channel: String) {
        val heard = heard(title, channel)
        // То же название уже слушали с известным артистом (плеер системы) — это оно.
        if (channel.isBlank()) sql.query(
            "SELECT DISTINCT track_id FROM yt_match WHERE title = ? AND channel <> '' AND track_id IS NOT NULL AND is_deleted = 0", listOf(title),
        ) { it.string(0)!! }.singleOrNull()?.let { return save(title, channel, it, "AUTO") }
        val local = localCandidates()
        val known = local.flatMapTo(HashSet()) { c -> c.artists.map(TitleReader::key) }
        // Своя история без сети — только при уверенном совпадении автора; иначе сравниваем со всем каталогом.
        if (heard.artist != null) (TrackMatcher.match(heard, local, known) as? MatchResult.Found)?.let { return save(title, channel, it.track.trackId, "AUTO") }
        val found = queries(heard).flatMap { catalog(it) }.distinctBy { it.deezerId }
        when (val r = TrackMatcher.match(heard, local + found, known)) {
            is MatchResult.Found -> save(title, channel, adopt(r.track), "AUTO")
            MatchResult.Unsure -> save(title, channel, null, "UNSURE")
            MatchResult.None -> save(title, channel, null, "NONE")
        }
    }

    private fun queries(h: Heard): List<String> =
        TitleReader.read(h.title, h.artist).map { r -> listOfNotNull(r.artist?.let { TitleReader.artists(it).last() }, r.title).joinToString(" ") }.distinct().take(6)

    private fun heard(title: String, channel: String): Heard {
        val rows = sql.query(
            "SELECT duration_sec, track_sec, album FROM yt_watch WHERE is_deleted = 0 AND source = 'YTM' AND title = ? AND COALESCE(channel, '') = ?",
            listOf(title, channel),
        ) { Triple(it.long(0)?.toInt(), it.long(1)?.toInt(), it.string(2)) }
        return Heard(
            title, channel.ifBlank { null }, rows.firstNotNullOfOrNull { it.third }, rows.firstNotNullOfOrNull { it.second }, rows.mapNotNull { it.first },
        )
    }

    private fun localCandidates(): List<TrackCandidate> = sql.query(
        """
        SELECT t.id, t.name, t.duration_ms, t.isrc, al.name, al.image_url, t.spotify_id, group_concat(a.name, '$SEP')
        FROM track t JOIN track_artist ta ON ta.track_id = t.id AND ta.is_deleted = 0 JOIN artist a ON a.id = ta.artist_id
        LEFT JOIN album al ON al.id = t.album_id WHERE t.is_deleted = 0 GROUP BY t.id
        """.trimIndent(),
    ) {
        TrackCandidate(
            it.string(1)!!, it.string(7).orEmpty().split(SEP), ((it.long(2) ?: 0) / 1000).toInt(), it.string(4), it.string(5), it.string(3),
            trackId = it.string(0), rank = if (it.string(6)!!.startsWith(DEEZER)) 0 else 1,
        )
    }

    /** Варианты для выбора вручную: своя история и каталог. */
    suspend fun search(query: String): List<TrackCandidate> {
        val words = query.lowercase().split(' ').filter { it.isNotBlank() }
        val local = localCandidates().filter { c -> val s = (c.title + " " + c.artists.joinToString(" ")).lowercase(); words.all { it in s } }.take(8)
        // Одна запись бывает в каталоге много раз (сингл, альбом, переиздания).
        val found = catalog(query).distinctBy { Triple(TitleReader.key(it.title), it.artists, it.durationSec) }.filter { c -> local.none { (it.isrc != null && it.isrc == c.isrc) } }.take(20)
        return local + found
    }

    /** Выбор пользователя; автоматика его больше не меняет. */
    suspend fun choose(title: String, channel: String, track: TrackCandidate) = save(title, channel, adopt(track), "MANUAL")

    /** Это не музыка (ролик, трейлер): время перейдёт в YouTube. */
    fun ignore(title: String, channel: String) = save(title, channel, null, "IGNORED")

    /** Что из YouTube Music ещё не распознано. */
    fun unmatched(): List<YtMusicTitle> = titles("m.track_id IS NULL AND COALESCE(m.state, '') <> 'IGNORED'", emptyList())

    /** Под какими названиями этот трек звучал в YouTube Music. */
    fun titlesOf(trackId: String): List<YtMusicTitle> = titles("m.track_id = ?", listOf(trackId))

    private fun titles(where: String, args: List<Any?>) = sql.query(
        """
        SELECT w.title, COALESCE(w.channel, ''), COUNT(*), SUM(COALESCE(w.duration_sec, 240)) FROM yt_watch w
        LEFT JOIN yt_match m ON m.title = w.title AND m.channel = COALESCE(w.channel, '') AND m.is_deleted = 0
        WHERE w.is_deleted = 0 AND w.source = 'YTM' AND $where
        GROUP BY w.title, COALESCE(w.channel, '') ORDER BY COUNT(*) DESC, MAX(w.watched_at) DESC
        """.trimIndent(),
        args,
    ) { YtMusicTitle(it.string(0)!!, it.string(1)!!, (it.long(2) ?: 0).toInt(), (it.long(3) ?: 0) * 1000) }

    private fun save(title: String, channel: String, trackId: String?, state: String) {
        writer.write {
            upsert(
                "yt_match",
                mapOf("id" to Ids.v5("yt-match:$title\n$channel"), "title" to title, "channel" to channel, "track_id" to trackId, "state" to state, "checked_at" to nowMs()),
            )
        }
    }

    // ---------- Каталог ----------

    /** Трек кандидата в своей базе: уже известный или новый из каталога. */
    private suspend fun adopt(c: TrackCandidate): String {
        c.trackId?.let { return it }
        c.isrc?.let { isrc -> trackByIsrc(isrc)?.let { return it } }
        val deezerId = requireNotNull(c.deezerId)
        val full = runCatching { contributors(deezerId) }.getOrNull()
        val artists = full?.artists?.ifEmpty { null } ?: c.artists.map { MusicCatalog.DeezerArtist(null, it, null) }
        val same = TrackMatcher.match(Heard(c.title, artists.first().name, c.album, c.durationSec), localCandidates())
        (same as? MatchResult.Found)?.track?.trackId?.let { return it }

        val trackId = Ids.spotify("track", "$DEEZER$deezerId")
        writer.write {
            val artistIds = artists.map { a ->
                artistByName(a.name) ?: run {
                    val key = "$DEEZER${a.id ?: TitleReader.key(a.name)}"
                    // genres_fetched_at заполнен сразу: сборщик Spotify не должен искать у себя артиста Deezer.
                    Ids.spotify("artist", key).also { upsert("artist", mapOf("id" to it, "spotify_id" to key, "name" to a.name, "image_url" to a.imageUrl, "genres_fetched_at" to nowMs())) }
                }
            }.distinct()
            val albumId = c.album?.let { name ->
                albumOf(name, artistIds.first()) ?: run {
                    val key = "$DEEZER${full?.albumId ?: "$deezerId-album"}"
                    Ids.spotify("album", key).also { upsert("album", mapOf("id" to it, "spotify_id" to key, "name" to name, "image_url" to c.coverUrl, "release_date" to full?.releaseDate)) }
                }
            }
            upsert(
                "track",
                mapOf("id" to trackId, "spotify_id" to "$DEEZER$deezerId", "name" to c.title, "album_id" to albumId, "duration_ms" to c.durationSec * 1000L, "isrc" to c.isrc),
            )
            artistIds.forEachIndexed { i, a ->
                upsert("track_artist", mapOf("id" to Ids.link("track-artist", trackId, a), "track_id" to trackId, "artist_id" to a, "position" to i.toLong()))
            }
        }
        return trackId
    }

    private fun trackByIsrc(isrc: String): String? =
        sql.queryOne("SELECT id FROM track WHERE isrc = ? AND is_deleted = 0 ORDER BY spotify_id LIKE '$DEEZER%' LIMIT 1", listOf(isrc)) { it.string(0) }

    private fun artistByName(name: String): String? {
        val key = TitleReader.key(name)
        return sql.query("SELECT id, name, spotify_id FROM artist WHERE is_deleted = 0") { Triple(it.string(0)!!, it.string(1)!!, it.string(2)!!) }
            .filter { TitleReader.key(it.second) == key }.minByOrNull { it.third.startsWith(DEEZER) }?.first
    }

    private fun albumOf(name: String, artistId: String): String? = sql.query(
        "SELECT DISTINCT al.id, al.name FROM album al JOIN track t ON t.album_id = al.id JOIN track_artist ta ON ta.track_id = t.id AND ta.artist_id = ? AND ta.is_deleted = 0",
        listOf(artistId),
    ) { it.string(0)!! to it.string(1)!! }.firstOrNull { TitleReader.key(it.second) == TitleReader.key(name) }?.first

    /** Трек или исполнитель, заведённый по Deezer, появился и в Spotify — дальше это одна запись. */
    fun regroup() {
        val mine = sql.query(
            "SELECT DISTINCT t.id, t.isrc FROM yt_match m JOIN track t ON t.id = m.track_id WHERE m.is_deleted = 0 AND t.spotify_id LIKE '$DEEZER%'",
        ) { it.string(0)!! to it.string(1) }
        if (mine.isEmpty()) return
        val all = localCandidates()
        val spotify = all.filter { it.rank == 1L }
        val artists = sql.query("SELECT id, name, spotify_id FROM artist WHERE is_deleted = 0") { Triple(it.string(0)!!, it.string(1)!!, it.string(2)!!) }
        val real = artists.filter { !it.third.startsWith(DEEZER) }.associateBy({ TitleReader.key(it.second) }, { it.first })
        val twins = artists.filter { it.third.startsWith(DEEZER) }.mapNotNull { a -> real[TitleReader.key(a.second)]?.let { a.first to it } }
        val moves = mine.mapNotNull { (id, isrc) ->
            val own = all.firstOrNull { it.trackId == id } ?: return@mapNotNull null
            val twin = isrc?.let { code -> spotify.firstOrNull { it.isrc == code } }
                ?: (TrackMatcher.match(Heard(own.title, own.artists.first(), own.album, own.durationSec), spotify) as? MatchResult.Found)?.track
            twin?.trackId?.let { id to it }
        }
        if (moves.isEmpty() && twins.isEmpty()) return
        writer.write {
            for ((from, to) in moves) for (m in sql.query("SELECT id FROM yt_match WHERE track_id = ?", listOf(from)) { it.string(0)!! }) {
                upsert("yt_match", LinkedHashMap(SyncWriter.readRow(sql, SyncSchema.table("yt_match")!!, m)!!).apply { put("track_id", to) })
            }
            for ((from, to) in twins) {
                val links = sql.query("SELECT track_id, position, id FROM track_artist WHERE artist_id = ? AND is_deleted = 0", listOf(from)) { Triple(it.string(0)!!, it.long(1) ?: 0, it.string(2)!!) }
                for ((track, position, link) in links) {
                    softDelete("track_artist", link)
                    upsert("track_artist", mapOf("id" to Ids.link("track-artist", track, to), "track_id" to track, "artist_id" to to, "position" to position))
                }
                softDelete("artist", from)
            }
        }
    }

    companion object {
        /** Начало `spotify_id` у записей, которых нет в Spotify. */
        const val DEEZER = "deezer:"
        private const val SEP = "\u001F"
        private const val BATCH = 40
        private const val PAUSE_MS = 400L
        private const val RETRY_MS = 30 * 86_400_000L
    }
}
