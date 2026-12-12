package app.yearbook.collector.mal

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
            ingest.recordMal(accountId, mediaId, e, baseline)
        }
        // При первом импорте история уже записана выше — только отмечаем, что досчитывать нечего.
        backfillOnce(accountId, alreadyDone = baseline)
        // Локальный список (до входа в MAL): бесспорное сводим сами, остальное ждёт выбора пользователя.
        runCatching { MalMerge(api, ingest, sql).autoResolve() }
    }

    /** Один раз для данных, импортированных до появления восстановления истории. */
    private fun backfillOnce(accountId: String, alreadyDone: Boolean) {
        val flag = importedFlag(accountId)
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

    companion object {
        /** Ключ local_state: список аккаунта импортирован хотя бы раз. */
        internal fun importedFlag(accountId: String) = "mal.history.v1:$accountId"
    }
}

/** Записать состояние тайтла в списке: карточка, жанры, запись списка и наблюдение прогресса. */
internal fun Ingest.recordMal(accountId: String, mediaId: String, e: MalEntry, baseline: Boolean) {
    writerForCollectors.write {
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
            val genreId = with(this@recordMal) { genreUpsert(if (e.kind == MediaKind.ANIME) GenreDomain.ANIME else GenreDomain.MANGA, g) }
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
                "mal_updated_at" to e.updatedAtMs, "utc_offset_min" to utcOffset(e.updatedAtMs), "status" to e.status.name,
                "score" to e.score.toLong(), "progress_episodes" to e.progressEpisodes.toLong(),
                "progress_chapters" to e.progressChapters.toLong(), "progress_volumes" to e.progressVolumes.toLong(),
                "is_baseline" to baseline,
            ),
        )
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
