package app.yearbook.analytics

import app.yearbook.core.CivilDate
import app.yearbook.core.Ids
import app.yearbook.core.Period
import app.yearbook.domain.SessionSource
import app.yearbook.sql.SqlPort
import app.yearbook.analytics.OpenSessions.END
import app.yearbook.analytics.OpenSessions.JOIN

class GameSessionRow(
    val gameId: String, val title: String, val coverUrl: String?, val source: SessionSource,
    val interval: Interval, val activeMs: Long?,
)

class HabitSessionRow(
    val habitId: String, val name: String, val category: String, val colorArgb: Long,
    val interval: Interval, val quantity: Double?,
)

class AppSessionRow(val appId: String, val label: String, val category: String, val interval: Interval)

class PlayRow(
    val playId: String, val trackId: String, val trackName: String, val albumId: String?, val albumName: String?,
    val albumImage: String?, val contextId: String?, val contextName: String?, val contextType: String?,
    val interval: Interval,
    /** Откуда прослушивание: SPOTIFY или YTM (YouTube Music). */
    val service: String = "SPOTIFY",
)

class TrackArtist(val trackId: String, val artistId: String, val artistName: String, val imageUrl: String?)

data class MalDeltaRow(
    val mediaId: String, val title: String, val kind: String, val imageUrl: String?, val at: Long, val offsetMin: Int,
    val deltaEpisodes: Int, val deltaChapters: Int, val deltaVolumes: Int, val averageEpisodeSec: Int?,
)

/** Просмотр фильма или серий: интервал заканчивается в момент отметки. */
class WatchRow(val itemId: String, val title: String, val posterUrl: String?, val kind: String, val episodes: Int, val interval: Interval)

class VideoRow(val source: String, val title: String, val channel: String?, val interval: Interval)

class SteamDailyDelta(val gameId: String, val date: CivilDate, val minutes: Long)

/**
 * Конец незакрытой сессии для расчётов. Сессии коллекторов (процесс, Steam presence) закрывает только устройство,
 * которое их открыло, и только когда снова запустится. До этого «до сейчас» росло бы без конца: упал демон во время
 * игры, ПК неделю выключен — и на телефоне игра идёт неделю. Поэтому:
 *  - своя сессия (пульс есть локально, `session_heartbeat` не синхронизируется) — до последнего пульса плюс запас;
 *    пока коллектор жив, это «сейчас»;
 *  - чужая (пульса здесь нет) — не дольше [MAX_FOREIGN_MS] от начала; закроет её само устройство, итог придёт синхронизацией;
 *  - таймеры привычек и прочие ручные сессии — «сейчас»: их держит открытыми пользователь.
 */
object OpenSessions {
    /** Пульс процесс-детектора — 15 с, Steam — 60 с; запас покрывает пропущенный опрос. */
    const val HEARTBEAT_SLACK_MS = 3 * 60_000L
    const val MAX_FOREIGN_MS = 12 * 3_600_000L

    /** Подключение пульса к сессии `s`. */
    const val JOIN = "LEFT JOIN session_heartbeat h ON h.session_id = s.id"

    /** Выражение конца сессии `s`; один параметр — текущее время. Нужен [JOIN]. */
    const val END = "COALESCE(s.ended_at, MIN(?, CASE WHEN s.source IN ('PROCESS', 'STEAM_PRESENCE') " +
        "THEN COALESCE(h.last_seen_at + $HEARTBEAT_SLACK_MS, s.started_at + $MAX_FOREIGN_MS) ELSE 9223372036854775807 END))"
}

/** Срез данных за период — вход для расчёта статистики и Wrapped. */
class ActivityData(
    val period: Period,
    val games: List<GameSessionRow>,
    val habits: List<HabitSessionRow>,
    val apps: List<AppSessionRow>,
    val plays: List<PlayRow>,
    val trackArtists: Map<String, List<TrackArtist>>,
    val artistGenres: Map<String, List<String>>,
    val gameGenres: Map<String, List<String>>,
    val mal: List<MalDeltaRow>,
    val malGenres: Map<String, List<String>>,
    val steamDaily: List<SteamDailyDelta>,
    val watches: List<WatchRow> = emptyList(),
    val videos: List<VideoRow> = emptyList(),
)

/**
 * Загрузка среза за период одним проходом по индексам. Все запросы учитывают soft delete и
 * merged_into_id (каноническая игра). Объём за год — десятки тысяч строк, это миллисекунды.
 */
class AnalyticsRepository(private val sql: SqlPort, private val nowMs: () -> Long) {

    fun load(period: Period): ActivityData {
        val now = nowMs()
        val args = listOf(now, period.end, now, period.start)
        val games = sql.query(
            """
            SELECT COALESCE(g.merged_into_id, g.id), COALESCE(cg.title, g.title), COALESCE(cg.cover_url, g.cover_url),
                   s.source, s.started_at, $END, s.utc_offset_min, s.active_ms
            FROM activity_session s
            JOIN game g ON g.id = s.game_id
            LEFT JOIN game cg ON cg.id = g.merged_into_id
            $JOIN
            WHERE s.kind = 'GAME' AND s.is_deleted = 0 AND g.is_hidden = 0
              AND s.started_at < ? AND $END > ?
            """.trimIndent(),
            args,
        ) {
            GameSessionRow(
                it.string(0)!!, it.string(1)!!, it.string(2), SessionSource.valueOf(it.string(3)!!),
                Interval(it.long(4)!!, it.long(5)!!, it.long(6)!!.toInt()), it.long(7),
            )
        }.map { it.clipTo(period) }

        val habits = sql.query(
            """
            SELECT hb.id, hb.name, hb.category, hb.color_argb, s.started_at, $END, s.utc_offset_min, s.quantity
            FROM activity_session s JOIN habit hb ON hb.id = s.habit_id
            $JOIN
            WHERE s.kind = 'HABIT' AND s.is_deleted = 0 AND hb.is_deleted = 0
              AND s.started_at < ? AND $END > ?
            """.trimIndent(),
            args,
        ) {
            HabitSessionRow(
                it.string(0)!!, it.string(1)!!, it.string(2)!!, it.long(3)!!,
                Interval(it.long(4)!!, it.long(5)!!, it.long(6)!!.toInt()).clip(period), it.double(7),
            )
        }

        val apps = sql.query(
            """
            SELECT a.id, a.label, a.category, s.started_at, $END, s.utc_offset_min
            FROM activity_session s JOIN tracked_app a ON a.id = s.app_id
            $JOIN
            WHERE s.kind = 'APP' AND s.is_deleted = 0 AND a.game_id IS NULL
              AND s.started_at < ? AND $END > ?
            """.trimIndent(),
            args,
        ) { AppSessionRow(it.string(0)!!, it.string(1)!!, it.string(2)!!, Interval(it.long(3)!!, it.long(4)!!, it.long(5)!!.toInt()).clip(period)) }

        val plays = sql.query(
            """
            SELECT p.id, t.id, t.name, al.id, al.name, al.image_url, c.id, c.name, c.type,
                   p.started_at, p.started_at + p.ms_played, p.utc_offset_min, p.service
            FROM music_play p
            JOIN track t ON t.id = p.track_id
            LEFT JOIN album al ON al.id = t.album_id
            LEFT JOIN playback_context c ON c.id = p.context_id
            WHERE p.started_at >= ? AND p.started_at < ?
            """.trimIndent(),
            listOf(period.start, period.end),
        ) {
            PlayRow(
                it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3), it.string(4), it.string(5),
                it.string(6), it.string(7), it.string(8), Interval(it.long(9)!!, it.long(10)!!, it.long(11)!!.toInt()), it.string(12)!!,
            )
        }

        val trackArtists = sql.query(
            """
            SELECT ta.track_id, a.id, a.name, a.image_url FROM track_artist ta JOIN artist a ON a.id = ta.artist_id
            WHERE ta.is_deleted = 0 AND ta.track_id IN (
                SELECT track_id FROM music_play WHERE started_at >= ? AND started_at < ?)
            ORDER BY ta.track_id, ta.position
            """.trimIndent(),
            listOf(period.start, period.end),
        ) { TrackArtist(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3)) }.groupBy { it.trackId }

        val artistGenres = linkGenres("artist_genre", "artist_id")
        val gameGenres = linkGenres("game_genre", "game_id")
        val malGenres = linkGenres("mal_media_genre", "media_id")

        // Дельты считаются по всей истории (нужно предыдущее наблюдение), затем фильтруются по периоду.
        val mal = sql.query(
            """
            SELECT * FROM (
                SELECT o.media_id, m.title, m.kind, m.image_url, o.mal_updated_at, o.utc_offset_min,
                       o.progress_episodes - LAG(o.progress_episodes, 1, CASE WHEN o.is_baseline THEN o.progress_episodes ELSE 0 END) OVER w,
                       o.progress_chapters - LAG(o.progress_chapters, 1, CASE WHEN o.is_baseline THEN o.progress_chapters ELSE 0 END) OVER w,
                       o.progress_volumes - LAG(o.progress_volumes, 1, CASE WHEN o.is_baseline THEN o.progress_volumes ELSE 0 END) OVER w,
                       m.average_episode_sec
                FROM mal_progress_observation o JOIN mal_media m ON m.id = o.media_id
                WHERE o.is_deleted = 0 AND o.media_id NOT IN ($MAL_MIXED)
                WINDOW w AS (PARTITION BY o.account_id, o.media_id ORDER BY o.mal_updated_at)
            ) WHERE mal_updated_at >= ? AND mal_updated_at < ?
            """.trimIndent(),
            listOf(Ids.malLocalAccount, Ids.malLocalAccount, period.start, period.end),
        ) {
            MalDeltaRow(
                it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3), it.long(4)!!, it.long(5)!!.toInt(),
                it.long(6)!!.toInt(), it.long(7)!!.toInt(), it.long(8)!!.toInt(), it.long(9)?.toInt(),
            )
        }.plus(mixedMal(period)).filter { it.deltaEpisodes > 0 || it.deltaChapters > 0 || it.deltaVolumes > 0 }

        val steamDaily = sql.query(
            """
            SELECT * FROM (
                SELECT COALESCE(g.merged_into_id, g.id) AS gid, s.local_date AS d,
                       s.playtime_forever_min - LAG(s.playtime_forever_min) OVER (
                           PARTITION BY s.account_id, s.app_id ORDER BY s.local_date) AS delta
                FROM steam_playtime_snapshot s JOIN game g ON g.id = s.game_id
                WHERE s.is_deleted = 0
            ) WHERE delta > 0 AND d >= ? AND d < ?
            """.trimIndent(),
            listOf(period.startDate.toString(), period.endDateExclusive.toString()),
        ) { SteamDailyDelta(it.string(0)!!, CivilDate.parse(it.string(1)!!), it.long(2)!!) }

        val watches = sql.query(
            """
            SELECT i.id, i.title, i.poster_url, i.kind, e.episodes, e.watched_at, e.minutes, e.utc_offset_min
            FROM watch_event e JOIN watch_item i ON i.id = e.item_id
            WHERE e.is_deleted = 0 AND i.is_deleted = 0 AND e.watched_at > ? AND e.watched_at - e.minutes * 60000 < ?
            """.trimIndent(),
            listOf(period.start, period.end),
        ) {
            val at = it.long(5)!!
            WatchRow(it.string(0)!!, it.string(1)!!, it.string(2), it.string(3)!!, (it.long(4) ?: 0).toInt(),
                Interval(at - it.long(6)!! * 60_000, at, it.long(7)!!.toInt()).clip(period))
        }

        // Длительность YouTube известна не всегда: без неё считаем 4 минуты (средний ролик/трек).
        // Распознанное из YouTube Music уже в plays; отмеченное «не музыка» — обычное видео.
        val videos = sql.query(
            """
            SELECT CASE WHEN m.state = 'IGNORED' THEN 'YT' ELSE w.source END, w.title, w.channel, w.watched_at, COALESCE(w.duration_sec, 240), w.utc_offset_min
            FROM yt_watch w
            LEFT JOIN yt_match m ON w.source = 'YTM' AND m.title = w.title AND m.channel = COALESCE(w.channel, '') AND m.is_deleted = 0
            WHERE w.is_deleted = 0 AND w.watched_at >= ? AND w.watched_at < ? AND w.id NOT IN (SELECT id FROM music_play WHERE service = 'YTM')
            """.trimIndent(),
            listOf(period.start, period.end),
        ) {
            val at = it.long(3)!!
            VideoRow(it.string(0)!!, it.string(1)!!, it.string(2), Interval(at, at + it.long(4)!! * 1000, it.long(5)!!.toInt()))
        }

        return ActivityData(period, games, habits, apps, plays, trackArtists, artistGenres, gameGenres, mal, malGenres, steamDaily, watches, videos)
    }

    /**
     * Игры за всё время: большее из Steam playtime_forever (знает время до установки Yearbook) и своих сессий.
     * Сессии одной игры из процесс-детектора, Steam presence и с двух ПК пересекаются, поэтому свои считаются
     * объединением, как и за период ([StatsCalculator]). Сумма длин удваивала время у каждой игры из Steam.
     * [Ranked.count] — отрезки объединения: одна игра, увиденная двумя источниками, — одна сессия.
     */
    fun allTimeGames(): List<Ranked> {
        val games = sql.query(
            """
            WITH steam AS (
                SELECT COALESCE(g.merged_into_id, g.id) AS gid, MAX(s.playtime_forever_min) * 60000 AS ms
                FROM steam_playtime_snapshot s JOIN game g ON g.id = s.game_id
                WHERE s.is_deleted = 0 GROUP BY s.account_id, s.app_id
            ), steam_by_game AS (SELECT gid, SUM(ms) AS ms FROM steam GROUP BY gid)
            SELECT g.id, g.title, g.cover_url, COALESCE(st.ms, 0)
            FROM game g LEFT JOIN steam_by_game st ON st.gid = g.id
            WHERE g.is_deleted = 0 AND g.merged_into_id IS NULL AND g.is_hidden = 0
            """.trimIndent(),
        ) { Ranked(it.string(0)!!, it.string(1)!!, it.string(2), it.long(3)!!) }
        val tracked = sql.query(
            """
            SELECT COALESCE(g.merged_into_id, g.id), s.started_at, $END
            FROM activity_session s JOIN game g ON g.id = s.game_id
            $JOIN
            WHERE s.kind = 'GAME' AND s.is_deleted = 0
            """.trimIndent(),
            listOf(nowMs()),
        ) { it.string(0)!! to Interval(it.long(1)!!, it.long(2)!!) }
            .groupBy({ it.first }, { it.second })
            .mapValues { Intervals.union(it.value) }
        return games.mapNotNull { g ->
            val union = tracked[g.id].orEmpty()
            val total = maxOf(g.valueMs, union.sumOf { it.length })
            if (total > 0) g.copy(valueMs = total, count = union.size) else null
        }.sortedByDescending { it.valueMs }
    }

    private companion object {
        /** Тайтлы с отметками и в локальном списке, и в MAL. Два параметра: [Ids.malLocalAccount] дважды. */
        const val MAL_MIXED = "SELECT media_id FROM mal_progress_observation WHERE is_deleted = 0 AND account_id = ? " +
            "INTERSECT SELECT media_id FROM mal_progress_observation WHERE is_deleted = 0 AND account_id <> ?"
    }

    private class MalObs(val row: MalDeltaRow, val local: Boolean, val baseline: Boolean)

    /**
     * Тайтлы, которые отмечались и локально (без входа), и в MAL: две истории одного просмотра. Наблюдения сводятся
     * в одну ленту, и засчитывается только прогресс сверх уже достигнутого — серия не считается дважды.
     * После последней локальной отметки лента одна, и дельты снова обычные (работает пересмотр).
     */
    private fun mixedMal(period: Period): List<MalDeltaRow> = sql.query(
        """
        SELECT o.media_id, m.title, m.kind, m.image_url, o.mal_updated_at, o.utc_offset_min,
               o.progress_episodes, o.progress_chapters, o.progress_volumes, m.average_episode_sec, o.account_id, o.is_baseline
        FROM mal_progress_observation o JOIN mal_media m ON m.id = o.media_id
        WHERE o.is_deleted = 0 AND o.media_id IN ($MAL_MIXED)
        ORDER BY o.mal_updated_at
        """.trimIndent(),
        listOf(Ids.malLocalAccount, Ids.malLocalAccount),
    ) {
        MalObs(
            MalDeltaRow(
                it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3), it.long(4)!!, it.long(5)!!.toInt(),
                it.long(6)!!.toInt(), it.long(7)!!.toInt(), it.long(8)!!.toInt(), it.long(9)?.toInt(),
            ),
            local = it.string(10) == Ids.malLocalAccount, baseline = it.long(11) == 1L,
        )
    }.groupBy { it.row.mediaId }.values.flatMap { obs ->
        val lastLocal = obs.indexOfLast { it.local }
        var ep = 0; var ch = 0; var vol = 0
        obs.mapIndexed { i, o ->
            val r = o.row
            // Базовое наблюдение — прогресс, набранный раньше: он поднимает планку, но в статистику не идёт.
            val skip = o.baseline && (o.local || i == 0)
            val delta = if (skip) r.copy(deltaEpisodes = 0, deltaChapters = 0, deltaVolumes = 0)
            else r.copy(deltaEpisodes = r.deltaEpisodes - ep, deltaChapters = r.deltaChapters - ch, deltaVolumes = r.deltaVolumes - vol)
            if (i <= lastLocal) {
                ep = maxOf(ep, r.deltaEpisodes); ch = maxOf(ch, r.deltaChapters); vol = maxOf(vol, r.deltaVolumes)
            } else {
                ep = r.deltaEpisodes; ch = r.deltaChapters; vol = r.deltaVolumes
            }
            delta
        }
    }.filter { it.at >= period.start && it.at < period.end }

    private fun linkGenres(table: String, key: String): Map<String, List<String>> =
        sql.query(
            "SELECT l.$key, g.name FROM $table l JOIN genre g ON g.id = l.genre_id WHERE l.is_deleted = 0 AND g.is_deleted = 0",
        ) { it.string(0)!! to it.string(1)!! }.groupBy({ it.first }, { it.second })

    private fun GameSessionRow.clipTo(p: Period) =
        GameSessionRow(gameId, title, coverUrl, source, interval.clip(p), activeMs)

    private fun Interval.clip(p: Period) = copy(start = maxOf(start, p.start), end = minOf(end, p.end))
}
