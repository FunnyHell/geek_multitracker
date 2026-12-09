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

interface MalApi {
    suspend fun me(): Pair<Long, String>
    suspend fun animeList(): List<MalEntry>
    suspend fun mangaList(): List<MalEntry>
}

/**
 * MyAnimeList: текущее состояние списка + наблюдения прогресса. Меняющиеся записи определяются
 * по list_status.updated_at. Наблюдения первого импорта помечены is_baseline — прогресс,
 * набранный до установки, не попадёт в итоги текущего года.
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
            record(accountId, mediaId, e, baseline)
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
