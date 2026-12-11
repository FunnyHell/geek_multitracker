package app.yearbook.collector.movies

import app.yearbook.core.Ids
import app.yearbook.core.WallClock
import app.yearbook.sql.SqlPort
import app.yearbook.sync.SyncWriter

enum class WatchStatus(val title: String) {
    WATCHING("Смотрю"), PLANNED("В планах"), COMPLETED("Просмотрено"), ON_HOLD("Отложено"), DROPPED("Брошено")
}

data class WatchItem(
    val id: String, val tmdbId: Long, val tv: Boolean, val title: String, val originalTitle: String?, val posterUrl: String?,
    val year: Int?, val genres: List<String>, val status: WatchStatus, val score: Int, val runtimeMin: Int?,
    val episodesTotal: Int?, val episodesWatched: Int, val watchedMinutes: Long, val lastWatched: Long?,
)

/**
 * Свой список фильмов и сериалов. Каждая отметка «посмотрел» — событие watch_event с минутами:
 * так время попадает в статистику за нужный день, а прогресс сериала считается отдельно в watch_item.
 */
class WatchList(private val sql: SqlPort, private val writer: SyncWriter, private val clock: WallClock) {

    fun idOf(tmdbId: Long, tv: Boolean) = Ids.v5("watch:${if (tv) "TV" else "MOVIE"}:$tmdbId")

    fun all(): List<WatchItem> = sql.query(
        """
        SELECT i.id, i.tmdb_id, i.kind, i.title, i.original_title, i.poster_url, i.year, i.genres, i.status, i.score, i.runtime_min,
               i.episodes_total, i.episodes_watched,
               (SELECT COALESCE(SUM(minutes), 0) FROM watch_event e WHERE e.item_id = i.id AND e.is_deleted = 0),
               (SELECT MAX(watched_at) FROM watch_event e WHERE e.item_id = i.id AND e.is_deleted = 0)
        FROM watch_item i WHERE i.is_deleted = 0 ORDER BY i.updated_at DESC
        """.trimIndent(),
    ) {
        WatchItem(
            it.string(0)!!, it.long(1)!!, it.string(2) == "TV", it.string(3)!!, it.string(4), it.string(5), it.long(6)?.toInt(),
            it.string(7)?.split('|')?.filter(String::isNotBlank).orEmpty(),
            runCatching { WatchStatus.valueOf(it.string(8)!!) }.getOrDefault(WatchStatus.PLANNED), (it.long(9) ?: 0).toInt(),
            it.long(10)?.toInt(), it.long(11)?.toInt(), (it.long(12) ?: 0).toInt(), it.long(13) ?: 0, it.long(14),
        )
    }

    fun find(tmdbId: Long, tv: Boolean): WatchItem? = all().firstOrNull { it.id == idOf(tmdbId, tv) }

    /** Добавить или обновить карточку (метаданные из TMDB, статус и оценка — свои). */
    fun save(d: MovieDetails, status: WatchStatus, score: Int? = null) {
        val id = idOf(d.id, d.tv)
        val old = find(d.id, d.tv)
        writer.write {
            upsert(
                "watch_item",
                mapOf(
                    "id" to id, "tmdb_id" to d.id, "kind" to if (d.tv) "TV" else "MOVIE", "title" to d.title,
                    "original_title" to d.originalTitle, "poster_url" to d.posterUrl, "year" to d.year?.toLong(),
                    "genres" to d.genres.joinToString("|"), "status" to status.name, "score" to (score ?: old?.score ?: 0).toLong(),
                    "runtime_min" to d.runtimeMin?.toLong(), "episodes_total" to d.episodes?.toLong(),
                    "episodes_watched" to (old?.episodesWatched ?: 0).toLong(),
                ),
            )
        }
    }

    fun setStatus(item: WatchItem, status: WatchStatus) = update(item, "status" to status.name)
    fun setScore(item: WatchItem, score: Int) = update(item, "score" to score.toLong())

    fun remove(item: WatchItem) = update(item, "is_deleted" to 1L)

    private fun update(item: WatchItem, vararg values: Pair<String, Any?>) {
        writer.write {
            sql.execute(
                "UPDATE watch_item SET ${values.joinToString { "${it.first} = ?" }}, updated_at = ? WHERE id = ?",
                values.map { it.second } + listOf(stamp.hlc, item.id),
            )
            touched("watch_item", item.id)
        }
    }

    /**
     * Отметить просмотр: фильм целиком ([episodes] = 0) или N серий. Минуты — длительность фильма или серий;
     * фильм после отметки становится «Просмотрено», сериал — «Смотрю» (или «Просмотрено» на последней серии).
     */
    fun markWatched(item: WatchItem, episodes: Int = 0, atMs: Long = clock.nowMs()) {
        val minutes = if (item.tv) episodes * (item.runtimeMin ?: 40) else item.runtimeMin ?: 110
        val watched = (item.episodesWatched + episodes).let { n -> item.episodesTotal?.let { minOf(n, it) } ?: n }
        val status = when {
            !item.tv -> WatchStatus.COMPLETED
            item.episodesTotal != null && watched >= item.episodesTotal -> WatchStatus.COMPLETED
            else -> WatchStatus.WATCHING
        }
        writer.write {
            upsert(
                "watch_event",
                mapOf(
                    "id" to Ids.v7(stamp.nowMs), "item_id" to item.id, "watched_at" to atMs,
                    "utc_offset_min" to clock.utcOffsetMinutes(atMs).toLong(), "episodes" to episodes.toLong(), "minutes" to minutes.toLong(),
                ),
            )
            sql.execute(
                "UPDATE watch_item SET episodes_watched = ?, status = ?, updated_at = ? WHERE id = ?",
                listOf(watched.toLong(), status.name, stamp.hlc, item.id),
            )
            touched("watch_item", item.id)
        }
    }

    /**
     * Указать число просмотренных серий: больше — новая отметка на разницу, меньше — снимаются (или урезаются)
     * последние отметки, чтобы часы в статистике не задвоились.
     */
    fun setEpisodes(item: WatchItem, n: Int) {
        val target = n.coerceAtLeast(0).let { v -> item.episodesTotal?.let { minOf(v, it) } ?: v }
        if (target > item.episodesWatched) return markWatched(item, target - item.episodesWatched)
        if (target == item.episodesWatched) return
        var extra = item.episodesWatched - target
        val events = sql.query(
            "SELECT id, episodes, minutes FROM watch_event WHERE item_id = ? AND is_deleted = 0 AND episodes > 0 ORDER BY watched_at DESC", listOf(item.id),
        ) { Triple(it.string(0)!!, (it.long(1) ?: 0).toInt(), it.long(2) ?: 0) }
        writer.write {
            for ((id, eps, min) in events) {
                if (extra <= 0) break
                if (eps <= extra) {
                    softDelete("watch_event", id); extra -= eps
                } else {
                    val left = eps - extra
                    sql.execute("UPDATE watch_event SET episodes = ?, minutes = ?, updated_at = ? WHERE id = ?", listOf(left.toLong(), min * left / eps, stamp.hlc, id))
                    touched("watch_event", id); extra = 0
                }
            }
            val status = if (item.status == WatchStatus.COMPLETED) WatchStatus.WATCHING else item.status
            sql.execute(
                "UPDATE watch_item SET episodes_watched = ?, status = ?, updated_at = ? WHERE id = ?",
                listOf(target.toLong(), status.name, stamp.hlc, item.id),
            )
            touched("watch_item", item.id)
        }
    }

    /** Отменить последнюю отметку (ошибся кнопкой). */
    fun undoLast(item: WatchItem) {
        val last = sql.query(
            "SELECT id, episodes FROM watch_event WHERE item_id = ? AND is_deleted = 0 ORDER BY watched_at DESC LIMIT 1", listOf(item.id),
        ) { it.string(0)!! to (it.long(1) ?: 0) }.firstOrNull() ?: return
        writer.write {
            sql.execute("UPDATE watch_event SET is_deleted = 1, updated_at = ? WHERE id = ?", listOf(stamp.hlc, last.first))
            touched("watch_event", last.first)
            sql.execute(
                "UPDATE watch_item SET episodes_watched = MAX(0, episodes_watched - ?), updated_at = ? WHERE id = ?",
                listOf(last.second, stamp.hlc, item.id),
            )
            touched("watch_item", item.id)
        }
    }
}
