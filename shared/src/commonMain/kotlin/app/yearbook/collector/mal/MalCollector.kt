package app.yearbook.collector.mal

import app.yearbook.analytics.StatsCalculator
import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.core.Ids
import app.yearbook.domain.GenreDomain
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

data class MalEntry(
    val kind: MediaKind,
    val malId: Long,
    val title: String,
    val titleEn: String?,
    val titleJa: String?,
    val mediaType: String?,
    val numEpisodes: Int?,
    val numChapters: Int?,
    val numVolumes: Int?,
    val averageEpisodeSec: Int?,
    val imageUrl: String?,
    val startSeason: String?,
    val genres: List<String>,
    val status: MalListStatus,
    val score: Int,
    val progressEpisodes: Int,
    val progressChapters: Int,
    val progressVolumes: Int,
    val isRepeating: Boolean,
    val startDate: String?,
    val finishDate: String?,
    val updatedAtMs: Long,
)

data class MalProgressUpdate(
    val kind: MediaKind,
    val malId: Long,
    val status: MalListStatus? = null,
    val episodes: Int? = null,
    val chapters: Int? = null,
    val volumes: Int? = null,
    val startDate: String? = null,
    val finishDate: String? = null,
)

interface MalApi {
    suspend fun me(): Pair<Long, String>
    suspend fun animeList(): List<MalEntry>
    suspend fun mangaList(): List<MalEntry>
    /** Записать прогресс в MAL; возвращает новое updated_at. */
    suspend fun updateProgress(update: MalProgressUpdate): Long = error("Запись в MAL не поддерживается")
}

/**
 * MyAnimeList: текущее состояние списка + наблюдения прогресса. Меняющиеся записи определяются
 * по list_status.updated_at. Наблюдения первого импорта помечены is_baseline — сами по себе они
 * не дают прогресса. Историю до установки восстанавливает [MalHistory] по датам начала/окончания из MAL.
 */
class MalCollector(
    private val api: MalApi,
    private val ingest: Ingest,
    private val sql: SqlPort,
) : ActivityCollector {

    override val id = "mal"
    override val kind = CollectorKind.CLOUD_POLL
    private var user: Pair<Long, String>? = null

    override fun leaseScopes() = listOfNotNull(user?.let { "mal:${it.first}" })

    override fun interval(state: HostState): Duration = if (state.onBattery) 3.hours else 1.hours

    override suspend fun collect() {
        val u = user ?: api.me().also { user = it }
        val accountId = Ids.account("MAL", u.first.toString())
        val baseline = sql.queryOne("SELECT 1 FROM mal_list_entry WHERE account_id = ? LIMIT 1", listOf(accountId)) { 1 } == null
        if (baseline) {
            ingest.writerForCollectors.write {
                upsert("integration_account", mapOf("id" to accountId, "provider" to "MAL", "external_user_id" to u.first.toString(), "display_name" to u.second))
            }
        }
        val known = sql.query("SELECT media_id, mal_updated_at FROM mal_list_entry WHERE account_id = ?", listOf(accountId)) {
            it.string(0)!! to it.long(1)!!
        }.toMap()
        for (e in api.animeList() + api.mangaList()) {
            val mediaId = Ids.malMedia(e.kind.name, e.malId)
            if (known[mediaId] == e.updatedAtMs) continue
            // Новый в списке тайтл (в т.ч. первый импорт) — его прогресс набирался раньше: раскладываем по датам.
            if (mediaId !in known) writeHistory(accountId, mediaId, e)
            record(accountId, mediaId, e, baseline)
        }
        // При первом импорте история уже записана выше — только отмечаем, что досчитывать нечего.
        backfillOnce(accountId, alreadyDone = baseline)
    }

    /** Один раз для данных, импортированных до появления восстановления истории. */
    private fun backfillOnce(accountId: String, alreadyDone: Boolean) {
        val flag = "mal.history.v1:$accountId"
        if (sql.queryOne("SELECT 1 FROM local_state WHERE key = ?", listOf(flag)) { 1 } != null) return
        if (!alreadyDone) backfill(accountId)
        sql.execute("INSERT INTO local_state(key, value) VALUES (?, '1') ON CONFLICT(key) DO NOTHING", listOf(flag))
    }

    private fun backfill(accountId: String) {
        val rows = sql.query(
            """
            SELECT e.media_id, m.kind, e.status, e.progress_episodes, e.progress_chapters, e.progress_volumes,
                   e.start_date, e.finish_date, o.mal_updated_at
            FROM mal_list_entry e
            JOIN mal_media m ON m.id = e.media_id
            JOIN mal_progress_observation o ON o.media_id = e.media_id AND o.account_id = e.account_id AND o.is_baseline = 1
            WHERE e.account_id = ? AND e.is_deleted = 0
            """.trimIndent(),
            listOf(accountId),
        ) {
            MalHistory.Source(
                mediaId = it.string(0)!!, status = MalListStatus.valueOf(it.string(2)!!),
                episodes = it.long(3)!!.toInt(), chapters = it.long(4)!!.toInt(), volumes = it.long(5)!!.toInt(),
                startDate = it.string(6), finishDate = it.string(7), untilMs = it.long(8)!!,
            )
        }
        for (r in rows) writeCheckpoints(accountId, r)
    }

    private fun writeHistory(accountId: String, mediaId: String, e: MalEntry) = writeCheckpoints(
        accountId,
        MalHistory.Source(mediaId, e.status, e.progressEpisodes, e.progressChapters, e.progressVolumes, e.startDate, e.finishDate, e.updatedAtMs),
    )

    private fun writeCheckpoints(accountId: String, src: MalHistory.Source) {
        val points = MalHistory.checkpoints(src) { ingest.utcOffset(it).toInt() }
        if (points.isEmpty()) return
        ingest.writerForCollectors.write {
            for (p in points) upsert(
                "mal_progress_observation",
                mapOf(
                    "id" to Ids.malObservation(accountId, src.mediaId, p.atMs), "account_id" to accountId, "media_id" to src.mediaId,
                    "mal_updated_at" to p.atMs, "utc_offset_min" to ingest.utcOffset(p.atMs), "status" to src.status.name,
                    "score" to 0L, "progress_episodes" to p.episodes.toLong(), "progress_chapters" to p.chapters.toLong(),
                    "progress_volumes" to p.volumes.toLong(), "is_baseline" to false,
                ),
            )
        }
    }

    internal fun record(accountId: String, mediaId: String, e: MalEntry, baseline: Boolean) {
        ingest.writerForCollectors.write {
            upsert(
                "mal_media",
                mapOf(
                    "id" to mediaId, "kind" to e.kind.name, "mal_id" to e.malId, "title" to e.title, "title_en" to e.titleEn,
                    "title_ja" to e.titleJa, "media_type" to e.mediaType, "num_episodes" to e.numEpisodes?.toLong(),
                    "num_chapters" to e.numChapters?.toLong(), "num_volumes" to e.numVolumes?.toLong(),
                    "average_episode_sec" to e.averageEpisodeSec?.toLong(), "image_url" to e.imageUrl, "start_season" to e.startSeason,
                ),
            )
            for (g in e.genres) {
                val genreId = with(ingest) { genreUpsert(if (e.kind == MediaKind.ANIME) GenreDomain.ANIME else GenreDomain.MANGA, g) }
                upsert("mal_media_genre", mapOf("id" to Ids.link("media-genre", mediaId, genreId), "media_id" to mediaId, "genre_id" to genreId))
            }
            upsert(
                "mal_list_entry",
                mapOf(
                    "id" to Ids.malListEntry(accountId, mediaId), "account_id" to accountId, "media_id" to mediaId,
                    "status" to e.status.name, "score" to e.score.toLong(), "progress_episodes" to e.progressEpisodes.toLong(),
                    "progress_chapters" to e.progressChapters.toLong(), "progress_volumes" to e.progressVolumes.toLong(),
                    "is_repeating" to e.isRepeating, "start_date" to e.startDate, "finish_date" to e.finishDate,
                    "mal_updated_at" to e.updatedAtMs,
                ),
            )
            upsert(
                "mal_progress_observation",
                mapOf(
                    "id" to Ids.malObservation(accountId, mediaId, e.updatedAtMs), "account_id" to accountId, "media_id" to mediaId,
                    "mal_updated_at" to e.updatedAtMs, "utc_offset_min" to ingest.utcOffset(e.updatedAtMs), "status" to e.status.name,
                    "score" to e.score.toLong(), "progress_episodes" to e.progressEpisodes.toLong(),
                    "progress_chapters" to e.progressChapters.toLong(), "progress_volumes" to e.progressVolumes.toLong(),
                    "is_baseline" to baseline,
                ),
            )
        }
    }
}

/**
 * Восстановление прогресса, набранного до установки. MAL отдаёт только итоговое состояние и даты
 * начала/окончания, поэтому прогресс раскладывается равномерно по дням между ними:
 * обе даты — по дням диапазона; одна — весь прогресс в эту дату; ни одной — в день последнего изменения.
 * Точки строго раньше [Source.untilMs]: настоящее наблюдение MAL остаётся последним, его дельта — 0.
 */
object MalHistory {
    data class Source(
        val mediaId: String,
        val status: MalListStatus,
        val episodes: Int,
        val chapters: Int,
        val volumes: Int,
        val startDate: String?,
        val finishDate: String?,
        val untilMs: Long,
    )

    data class Point(val atMs: Long, val episodes: Int, val chapters: Int, val volumes: Int)

    private const val MAX_POINTS = 60
    private const val EVENING_MS = 20 * Calendar.HOUR_MS

    /** MAL отдаёт даты как YYYY-MM-DD, YYYY-MM или YYYY. */
    fun parseDate(raw: String?): CivilDate? {
        val p = raw?.trim()?.split('-')?.mapNotNull { it.toIntOrNull() } ?: return null
        if (p.isEmpty() || p[0] < 1900) return null
        return runCatching { CivilDate(p[0], p.getOrElse(1) { 1 }.coerceIn(1, 12), p.getOrElse(2) { 1 }.coerceIn(1, 31)) }.getOrNull()
    }

    fun checkpoints(src: Source, offsetAt: (Long) -> Int): List<Point> {
        val units = maxOf(src.episodes, src.chapters, src.volumes)
        if (units <= 0) return emptyList()
        val untilDate = Calendar.localDate(src.untilMs, offsetAt(src.untilMs))
        val finish = parseDate(src.finishDate)?.coerceAtMost(untilDate)
        val start = parseDate(src.startDate)?.coerceAtMost(finish ?: untilDate)
        val (from, to) = when {
            start != null && finish != null -> start to finish
            finish != null -> finish to finish
            start != null -> start to untilDate
            else -> untilDate to untilDate
        }
        val days = (to.epochDay - from.epochDay).coerceAtLeast(0)
        val k = minOf(units.toLong(), days + 1, MAX_POINTS.toLong()).toInt().coerceAtLeast(1)
        val out = ArrayList<Point>(k)
        var last = Long.MIN_VALUE
        for (i in 1..k) {
            val day = from.plusDays(if (k == 1) days else days * (i - 1) / (k - 1))
            val guess = Calendar.startOfDayUtc(day, offsetAt(Calendar.startOfDayUtc(day, 0))) + EVENING_MS
            // Строго возрастающие и строго до настоящего наблюдения.
            val at = maxOf(minOf(guess, src.untilMs - (k - i + 1)), last + 1)
            last = at
            out += Point(at, src.episodes * i / k, src.chapters * i / k, src.volumes * i / k)
        }
        return out
    }
}

/** Строка «моего списка» для экранов аниме и манги. */
data class MalListItem(
    val mediaId: String,
    val malId: Long,
    val kind: MediaKind,
    val title: String,
    val imageUrl: String?,
    val status: MalListStatus,
    val score: Int,
    val episodes: Int,
    val totalEpisodes: Int?,
    val chapters: Int,
    val totalChapters: Int?,
    val volumes: Int,
    val totalVolumes: Int?,
    val startDate: String?,
    val finishDate: String?,
    val updatedAtMs: Long,
    /** Длительность серии по данным MAL; null — неизвестна (считаем 24 мин). */
    val episodeSec: Int? = null,
) {
    val progress: Int get() = if (kind == MediaKind.ANIME) episodes else chapters
    val total: Int? get() = if (kind == MediaKind.ANIME) totalEpisodes else totalChapters

    /** Сколько времени ушло на просмотренное/прочитанное: серии × длительность, главы × 5 мин. */
    val spentMs: Long get() = if (kind == MediaKind.ANIME) episodes * (episodeSec ?: StatsCalculator.DEFAULT_EPISODE_SEC) * 1000L
        else chapters * StatsCalculator.MANGA_MS_PER_CHAPTER
}

/**
 * Свой список MAL из локальной БД и отметка прогресса из приложения: +1 серия/глава уходит в MAL
 * (PATCH my_list_status) и сразу записывается локальным наблюдением, так что попадает в статистику.
 */
class MalListService(
    private val api: MalApi,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val today: () -> String,
) {
    fun list(kind: MediaKind): List<MalListItem> = sql.query(
        """
        SELECT m.id, m.mal_id, m.kind, m.title, m.image_url, e.status, e.score,
               e.progress_episodes, m.num_episodes, e.progress_chapters, m.num_chapters, e.progress_volumes, m.num_volumes,
               e.start_date, e.finish_date, e.mal_updated_at, m.average_episode_sec
        FROM mal_list_entry e JOIN mal_media m ON m.id = e.media_id
        WHERE e.is_deleted = 0 AND m.kind = ?
        ORDER BY e.mal_updated_at DESC
        """.trimIndent(),
        listOf(kind.name),
    ) {
        MalListItem(
            it.string(0)!!, it.long(1)!!, MediaKind.valueOf(it.string(2)!!), it.string(3)!!, it.string(4),
            MalListStatus.valueOf(it.string(5)!!), it.long(6)!!.toInt(),
            it.long(7)!!.toInt(), it.long(8)?.toInt(), it.long(9)!!.toInt(), it.long(10)?.toInt(),
            it.long(11)!!.toInt(), it.long(12)?.toInt(), it.string(13), it.string(14), it.long(15)!!, it.long(16)?.toInt(),
        )
    }

    /** Добавить тайтл из каталога в свой список MAL и сразу в локальную БД. */
    suspend fun addToList(d: MalDetails, status: MalListStatus): String {
        val inProgress = status == MalListStatus.WATCHING || status == MalListStatus.READING
        val startDate = if (inProgress) today() else null
        val updatedAt = api.updateProgress(MalProgressUpdate(kind = d.kind, malId = d.malId, status = status, startDate = startDate))
        val accountId = sql.queryOne(
            "SELECT id FROM integration_account WHERE provider = 'MAL' AND is_deleted = 0 ORDER BY updated_at DESC LIMIT 1", emptyList(),
        ) { it.string(0) } ?: error("Сначала войдите в MyAnimeList")
        val mediaId = Ids.malMedia(d.kind.name, d.malId)
        MalCollector(api, ingest, sql).record(
            accountId, mediaId,
            MalEntry(
                d.kind, d.malId, d.title, d.titleEn, d.titleJa, d.mediaType, d.episodes, d.chapters, d.volumes, d.episodeSec,
                d.imageUrl, d.season, d.genres, status, 0, 0, 0, 0, false, startDate, null, updatedAt,
            ),
            baseline = false,
        )
        return mediaId
    }

    /** Сразу указать, сколько серий (аниме) или глав (манга) пройдено. */
    suspend fun setProgress(item: MalListItem, value: Int): MalListItem = addProgress(item, value - item.progress)

    /** +[delta] к сериям (аниме) или главам (манга); минус — откат ошибочной отметки. Статус и даты — как на сайте MAL. */
    suspend fun addProgress(item: MalListItem, delta: Int = 1): MalListItem {
        val total = item.total
        val next = (item.progress + delta).coerceAtLeast(0).let { if (total != null) it.coerceAtMost(total) else it }
        val anime = item.kind == MediaKind.ANIME
        val inProgress = if (anime) MalListStatus.WATCHING else MalListStatus.READING
        val status = when {
            total != null && next >= total -> MalListStatus.COMPLETED
            item.status == MalListStatus.COMPLETED && next < (total ?: Int.MAX_VALUE) -> inProgress
            item.status == MalListStatus.PLAN_TO_WATCH || item.status == MalListStatus.PLAN_TO_READ -> inProgress
            else -> item.status
        }
        val startDate = item.startDate ?: today().takeIf { next > 0 }
        val finishDate = if (status == MalListStatus.COMPLETED) item.finishDate ?: today() else item.finishDate
        val volumes = if (!anime && status == MalListStatus.COMPLETED && item.totalVolumes != null) item.totalVolumes else item.volumes
        val updatedAt = api.updateProgress(
            MalProgressUpdate(
                kind = item.kind, malId = item.malId, status = status.takeIf { it != item.status },
                episodes = next.takeIf { anime }, chapters = next.takeIf { !anime },
                volumes = volumes.takeIf { !anime && it != item.volumes },
                startDate = startDate.takeIf { it != item.startDate }, finishDate = finishDate.takeIf { it != item.finishDate },
            ),
        )
        val updated = item.copy(
            status = status, episodes = if (anime) next else item.episodes, chapters = if (anime) item.chapters else next,
            volumes = volumes, startDate = startDate, finishDate = finishDate, updatedAtMs = updatedAt,
        )
        val accountId = sql.queryOne("SELECT account_id FROM mal_list_entry WHERE media_id = ? AND is_deleted = 0 LIMIT 1", listOf(item.mediaId)) { it.string(0) }
            ?: error("Тайтл не найден в локальном списке")
        val genres = sql.query(
            "SELECT g.name FROM mal_media_genre l JOIN genre g ON g.id = l.genre_id WHERE l.media_id = ? AND l.is_deleted = 0",
            listOf(item.mediaId),
        ) { it.string(0)!! }
        val media = sql.queryOne(
            "SELECT title_en, title_ja, media_type, average_episode_sec, start_season FROM mal_media WHERE id = ?", listOf(item.mediaId),
        ) { listOf(it.string(0), it.string(1), it.string(2), it.long(3)?.toString(), it.string(4)) }!!
        if (next < item.progress) {
            // Откат: свежие наблюдения выше нового значения убираются, иначе статистика посчитает серии
            // дважды (+1, −1, +1 = три серии вместо одной).
            val col = if (anime) "progress_episodes" else "progress_chapters"
            val floor = sql.queryOne(
                "SELECT COALESCE(MAX(mal_updated_at), 0) FROM mal_progress_observation WHERE account_id = ? AND media_id = ? AND is_deleted = 0 AND $col <= ?",
                listOf(accountId, item.mediaId, next.toLong()),
            ) { it.long(0) } ?: 0L
            val stale = sql.query(
                "SELECT id FROM mal_progress_observation WHERE account_id = ? AND media_id = ? AND is_deleted = 0 AND is_baseline = 0 AND $col > ? AND mal_updated_at > ?",
                listOf(accountId, item.mediaId, next.toLong(), floor),
            ) { it.string(0)!! }
            if (stale.isNotEmpty()) ingest.writerForCollectors.write { stale.forEach { softDelete("mal_progress_observation", it) } }
        }
        MalCollector(api, ingest, sql).record(
            accountId, item.mediaId,
            MalEntry(
                item.kind, item.malId, item.title, media[0], media[1], media[2], item.totalEpisodes, item.totalChapters, item.totalVolumes,
                media[3]?.toInt(), item.imageUrl, media[4], genres, updated.status, item.score,
                updated.episodes, updated.chapters, updated.volumes, false, updated.startDate, updated.finishDate, updatedAt,
            ),
            baseline = false,
        )
        return updated
    }
}
