package app.yearbook.collector.mal

import app.yearbook.analytics.StatsCalculator
import app.yearbook.core.Ids
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne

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
    /** Чей это список: [Ids.malLocalAccount] — отмечено здесь без входа в MAL. */
    val accountId: String = Ids.malLocalAccount,
) {
    val progress: Int get() = if (kind == MediaKind.ANIME) episodes else chapters
    val total: Int? get() = if (kind == MediaKind.ANIME) totalEpisodes else totalChapters
    val isLocal: Boolean get() = accountId == Ids.malLocalAccount

    /** Сколько времени ушло на просмотренное/прочитанное: серий × длительность, главы × 5 мин. */
    val spentMs: Long get() = if (kind == MediaKind.ANIME) episodes * (episodeSec ?: StatsCalculator.DEFAULT_EPISODE_SEC) * 1000L
        else chapters * StatsCalculator.MANGA_MS_PER_CHAPTER
}

/** Общий SELECT списка: порядок колонок — как у [MalListItem]. */
internal fun SqlPort.malItems(where: String, args: List<Any?>): List<MalListItem> = query(
    """
    SELECT m.id, m.mal_id, m.kind, m.title, m.image_url, e.status, e.score,
           e.progress_episodes, m.num_episodes, e.progress_chapters, m.num_chapters, e.progress_volumes, m.num_volumes,
           e.start_date, e.finish_date, e.mal_updated_at, m.average_episode_sec, e.account_id
    FROM mal_list_entry e JOIN mal_media m ON m.id = e.media_id
    WHERE e.is_deleted = 0 AND $where
    ORDER BY e.mal_updated_at DESC
    """.trimIndent(),
    args,
) {
    MalListItem(
        it.string(0)!!, it.long(1)!!, MediaKind.valueOf(it.string(2)!!), it.string(3)!!, it.string(4),
        MalListStatus.valueOf(it.string(5)!!), it.long(6)!!.toInt(),
        it.long(7)!!.toInt(), it.long(8)?.toInt(), it.long(9)!!.toInt(), it.long(10)?.toInt(),
        it.long(11)!!.toInt(), it.long(12)?.toInt(), it.string(13), it.string(14), it.long(15)!!, it.long(16)?.toInt(), it.string(17)!!,
    )
}

/** Последний аккаунт MAL, в который входили (локальный список сюда не относится). */
internal fun SqlPort.malAccount(): String? = queryOne(
    "SELECT id FROM integration_account WHERE provider = 'MAL' AND is_deleted = 0 ORDER BY updated_at DESC LIMIT 1", emptyList(),
) { it.string(0) }

/** Запись списка вместе с карточкой тайтла из локальной БД. */
internal fun SqlPort.malEntry(item: MalListItem): MalEntry {
    val genres = query(
        "SELECT g.name FROM mal_media_genre l JOIN genre g ON g.id = l.genre_id WHERE l.media_id = ? AND l.is_deleted = 0",
        listOf(item.mediaId),
    ) { it.string(0)!! }
    val media = queryOne(
        "SELECT title_en, title_ja, media_type, start_season FROM mal_media WHERE id = ?", listOf(item.mediaId),
    ) { listOf(it.string(0), it.string(1), it.string(2), it.string(3)) }!!
    return MalEntry(
        item.kind, item.malId, item.title, media[0], media[1], media[2], item.totalEpisodes, item.totalChapters, item.totalVolumes,
        item.episodeSec, item.imageUrl, media[3], genres, item.status, item.score,
        item.episodes, item.chapters, item.volumes, false, item.startDate, item.finishDate, item.updatedAtMs,
    )
}

/**
 * Мой список аниме и манги. Вход в MAL не нужен: без него ([api] = null) записи ведутся локально, под
 * [Ids.malLocalAccount], и синхронизируются только между своими устройствами. Со входом отметка сначала уходит в MAL
 * (PATCH my_list_status), затем записывается локальным наблюдением. И там и там прогресс попадает в статистику.
 *
 * Пока у тайтла есть локальная запись, показывается и меняется она; с MAL её сводит [MalMerge].
 */
class MalListService(
    private val api: MalApi?,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
    private val today: () -> String,
) {
    fun list(kind: MediaKind): List<MalListItem> = sql.malItems(
        """
        m.kind = ? AND (e.account_id = ? OR NOT EXISTS (
            SELECT 1 FROM mal_list_entry l WHERE l.media_id = e.media_id AND l.account_id = ? AND l.is_deleted = 0))
        """.trimIndent(),
        listOf(kind.name, Ids.malLocalAccount, Ids.malLocalAccount),
    ).distinctBy { it.mediaId }

    /** Добавить тайтл из каталога в свой список (и в MAL, если вход выполнен). */
    suspend fun addToList(d: MalDetails, status: MalListStatus): String {
        val inProgress = status == MalListStatus.WATCHING || status == MalListStatus.READING
        val done = status == MalListStatus.COMPLETED
        val startDate = if (inProgress) today() else null
        // «Завершено» — значит пройдено целиком. Когда — неизвестно, поэтому в статистику эти серии не идут (is_baseline).
        val episodes = d.episodes?.takeIf { done } ?: 0
        val chapters = d.chapters?.takeIf { done } ?: 0
        val volumes = d.volumes?.takeIf { done } ?: 0
        val anime = d.kind == MediaKind.ANIME
        val accountId: String
        val updatedAt: Long
        if (api == null) {
            accountId = Ids.malLocalAccount
            updatedAt = nowMs()
        } else {
            accountId = sql.malAccount() ?: error("список MAL ещё загружается, повторите через минуту")
            updatedAt = api.updateProgress(
                MalProgressUpdate(
                    kind = d.kind, malId = d.malId, status = status, startDate = startDate,
                    episodes = episodes.takeIf { anime && it > 0 }, chapters = chapters.takeIf { !anime && it > 0 },
                    volumes = volumes.takeIf { !anime && it > 0 },
                ),
            )
        }
        val mediaId = Ids.malMedia(d.kind.name, d.malId)
        record(
            accountId, mediaId,
            MalEntry(
                d.kind, d.malId, d.title, d.titleEn, d.titleJa, d.mediaType, d.episodes, d.chapters, d.volumes, d.episodeSec,
                d.imageUrl, d.season, d.genres, status, 0, episodes, chapters, volumes, false, startDate, null, updatedAt,
            ),
            baseline = true,
        )
        return mediaId
    }

    /** Сразу указать, сколько серий (аниме) или глав (манга) пройдено. */
    suspend fun setProgress(item: MalListItem, value: Int): MalListItem = addProgress(item, value - item.progress)

    /** +[delta] к сериям (аниме) или главам (манга); минус — откат ошибочной отметки. Статус и даты — как на сайте MAL. */
    suspend fun addProgress(item: MalListItem, delta: Int = 1): MalListItem {
        val total = item.total
        val next = (item.progress + delta).coerceAtLeast(0).let { if (total != null) it.coerceAtMost(total) else it }
        val inProgress = if (item.kind == MediaKind.ANIME) MalListStatus.WATCHING else MalListStatus.READING
        val status = when {
            total != null && next >= total -> MalListStatus.COMPLETED
            item.status == MalListStatus.COMPLETED && next < (total ?: Int.MAX_VALUE) -> inProgress
            item.status == MalListStatus.PLAN_TO_WATCH || item.status == MalListStatus.PLAN_TO_READ -> inProgress
            else -> item.status
        }
        return change(item, next, status)
    }

    /** Сменить статус. «Завершено» доводит прогресс до конца, остальные его не трогают. */
    suspend fun setStatus(item: MalListItem, status: MalListStatus): MalListItem =
        change(item, if (status == MalListStatus.COMPLETED) item.total ?: item.progress else item.progress, status)

    /** Убрать из списка запись, которой нет в MAL, вместе с её отметками. */
    fun removeLocal(item: MalListItem) {
        require(item.isLocal) { "Тайтл из списка MAL убирается на сайте MAL" }
        val marks = sql.query(
            "SELECT id FROM mal_progress_observation WHERE account_id = ? AND media_id = ? AND is_deleted = 0",
            listOf(Ids.malLocalAccount, item.mediaId),
        ) { it.string(0)!! }
        ingest.writerForCollectors.write {
            softDelete("mal_list_entry", Ids.malListEntry(Ids.malLocalAccount, item.mediaId))
            marks.forEach { softDelete("mal_progress_observation", it) }
        }
    }

    private suspend fun change(item: MalListItem, next: Int, status: MalListStatus): MalListItem {
        val anime = item.kind == MediaKind.ANIME
        val startDate = item.startDate ?: today().takeIf { next > 0 }
        val finishDate = if (status == MalListStatus.COMPLETED) item.finishDate ?: today() else item.finishDate
        val volumes = if (!anime && status == MalListStatus.COMPLETED && item.totalVolumes != null) item.totalVolumes else item.volumes
        val accountId: String
        val updatedAt: Long
        if (api == null || item.isLocal) {
            accountId = Ids.malLocalAccount
            updatedAt = nowMs()
            // Запись пришла из MAL (другое устройство или прежний вход): ведём её дальше локально, а исходное
            // состояние запоминаем — по нему MalMerge поймёт, менялось ли что-то в MAL тем временем.
            if (!item.isLocal) record(accountId, item.mediaId, sql.malEntry(item.copy(updatedAtMs = updatedAt - 1)), baseline = true)
        } else {
            accountId = item.accountId
            updatedAt = api.updateProgress(
                MalProgressUpdate(
                    kind = item.kind, malId = item.malId, status = status.takeIf { it != item.status },
                    episodes = next.takeIf { anime }, chapters = next.takeIf { !anime },
                    volumes = volumes.takeIf { !anime && it != item.volumes },
                    startDate = startDate.takeIf { it != item.startDate }, finishDate = finishDate.takeIf { it != item.finishDate },
                ),
            )
        }
        val updated = item.copy(
            status = status, episodes = if (anime) next else item.episodes, chapters = if (anime) item.chapters else next,
            volumes = volumes, startDate = startDate, finishDate = finishDate, updatedAtMs = updatedAt, accountId = accountId,
        )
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
        record(accountId, item.mediaId, sql.malEntry(updated), baseline = false)
        return updated
    }

    private fun record(accountId: String, mediaId: String, e: MalEntry, baseline: Boolean) =
        ingest.recordMal(accountId, mediaId, e, baseline)
}

/** Что оставить при расхождении локального списка с MAL. */
enum class MalChoice {
    /** Значения отсюда: уходят в MAL. */
    HERE,

    /** Значения из MAL: локальная запись убирается. */
    MAL,

    /** Не добавлять в MAL и больше не спрашивать (только для тайтлов, которых там нет). */
    KEEP_HERE,
}

/** Тайтл, который надо разобрать: [mal] = null — в MAL его нет. */
data class MalMergeItem(val here: MalListItem, val mal: MalListItem?)

/**
 * Сведение локального списка с MAL после входа. Без спроса решается только бесспорное ([autoResolve]):
 * записи совпадают или в MAL ничего не менялось с начала локальных отметок. Остальное возвращает [pending] —
 * выбирает пользователь.
 *
 * История отметок остаётся у обоих списков: статистика сводит её в одну ленту и серии не задваивает
 * (AnalyticsRepository.mixedMal). Удаляются лишь наблюдения выше выбранного прогресса.
 */
class MalMerge(private val api: MalApi?, private val ingest: Ingest, private val sql: SqlPort) {

    /** Всё, что ждёт решения. Пусто, пока список MAL не импортирован: иначе всё выглядело бы отсутствующим в MAL. */
    fun pending(): List<MalMergeItem> {
        val account = sql.malAccount() ?: return emptyList()
        if (sql.queryOne("SELECT 1 FROM local_state WHERE key = ?", listOf(MalCollector.importedFlag(account))) { 1 } == null) return emptyList()
        val here = sql.malItems("e.account_id = ?", listOf(Ids.malLocalAccount))
        if (here.isEmpty()) return emptyList()
        val mal = sql.malItems("e.account_id = ?", listOf(account)).associateBy { it.mediaId }
        val kept = kept()
        return here.map { MalMergeItem(it, mal[it.mediaId]) }.filter { it.mal != null || it.here.mediaId !in kept }
    }

    suspend fun autoResolve() {
        for (p in pending()) {
            val mal = p.mal ?: continue
            when {
                p.here.progress == mal.progress && p.here.status == mal.status -> resolve(p, MalChoice.MAL)
                unchangedInMal(p.here, mal) -> resolve(p, MalChoice.HERE)
            }
        }
    }

    suspend fun resolve(item: MalMergeItem, choice: MalChoice) {
        val here = item.here
        when (choice) {
            MalChoice.KEEP_HERE -> {
                require(item.mal == null) { "Тайтл есть в MAL" }
                saveKept(kept() + here.mediaId)
                return
            }
            MalChoice.MAL -> dropAbove(requireNotNull(item.mal) { "Тайтла нет в MAL" }, Ids.malLocalAccount)
            MalChoice.HERE -> {
                val account = item.mal?.accountId ?: sql.malAccount() ?: error("сначала войдите в MyAnimeList")
                val anime = here.kind == MediaKind.ANIME
                val updatedAt = requireNotNull(api) { "сначала войдите в MyAnimeList" }.updateProgress(
                    MalProgressUpdate(
                        kind = here.kind, malId = here.malId, status = here.status,
                        episodes = here.episodes.takeIf { anime }, chapters = here.chapters.takeIf { !anime },
                        volumes = here.volumes.takeIf { !anime }, startDate = here.startDate, finishDate = here.finishDate,
                    ),
                )
                dropAbove(here, account)
                val merged = here.copy(
                    score = item.mal?.score ?: here.score, startDate = here.startDate ?: item.mal?.startDate,
                    finishDate = here.finishDate ?: item.mal?.finishDate, updatedAtMs = updatedAt, accountId = account,
                )
                // Новый для MAL тайтл: его прогресс уже посчитан локальными отметками.
                ingest.recordMal(account, here.mediaId, sql.malEntry(merged), baseline = item.mal == null)
            }
        }
        ingest.writerForCollectors.write { softDelete("mal_list_entry", Ids.malListEntry(Ids.malLocalAccount, here.mediaId)) }
        saveKept(kept() - here.mediaId)
    }

    /** MAL не менялся с момента, от которого пошли локальные отметки: значит, они просто новее. */
    private fun unchangedInMal(here: MalListItem, mal: MalListItem): Boolean {
        val col = if (here.kind == MediaKind.ANIME) "progress_episodes" else "progress_chapters"
        val start = sql.queryOne(
            "SELECT mal_updated_at, status, $col FROM mal_progress_observation " +
                "WHERE account_id = ? AND media_id = ? AND is_deleted = 0 AND is_baseline = 1 ORDER BY mal_updated_at DESC LIMIT 1",
            listOf(Ids.malLocalAccount, here.mediaId),
        ) { Triple(it.long(0)!!, it.string(1)!!, it.long(2)!!.toInt()) } ?: return false
        return mal.updatedAtMs <= start.first && mal.status.name == start.second && mal.progress == start.third
    }

    /** Убрать у [accountId] наблюдения выше выбранного прогресса: эти серии признаны непросмотренными. */
    private fun dropAbove(chosen: MalListItem, accountId: String) {
        val col = if (chosen.kind == MediaKind.ANIME) "progress_episodes" else "progress_chapters"
        val stale = sql.query(
            "SELECT id FROM mal_progress_observation WHERE account_id = ? AND media_id = ? AND is_deleted = 0 AND $col > ?",
            listOf(accountId, chosen.mediaId, chosen.progress.toLong()),
        ) { it.string(0)!! }
        if (stale.isNotEmpty()) ingest.writerForCollectors.write { stale.forEach { softDelete("mal_progress_observation", it) } }
    }

    private fun kept(): Set<String> =
        sql.queryOne("SELECT value FROM local_state WHERE key = ?", listOf(KEPT)) { it.string(0) }?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()

    private fun saveKept(ids: Set<String>) {
        if (ids == kept()) return
        sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(KEPT, ids.joinToString(",")),
        )
    }

    private companion object {
        const val KEPT = "mal.merge.kept"
    }
}
