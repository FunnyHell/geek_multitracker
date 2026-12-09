package app.yearbook.collector.mal

import app.yearbook.auth.TokenManager
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.bool
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import kotlinx.serialization.json.JsonElement

/** MyAnimeList API v2 (https://myanimelist.net/apiconfig/references/api/v2). */
class MalWebApi(private val http: HttpClient, private val tokens: TokenManager) : MalApi {

    override suspend fun me(): Pair<Long, String> {
        val j = http.get("$BASE/users/@me") { bearerAuth(tokens.accessToken()) }.jsonOrThrow("MAL")
        return (j["id"].long ?: error("MAL: нет id")) to (j["name"].str ?: "")
    }

    override suspend fun animeList(): List<MalEntry> = paged(
        "$BASE/users/@me/animelist?limit=1000&nsfw=true&fields=list_status,num_episodes,average_episode_duration," +
            "genres,media_type,start_season,alternative_titles,main_picture",
    ) { parse(it, MediaKind.ANIME) }

    override suspend fun mangaList(): List<MalEntry> = paged(
        "$BASE/users/@me/mangalist?limit=1000&nsfw=true&fields=list_status,num_chapters,num_volumes," +
            "genres,media_type,alternative_titles,main_picture",
    ) { parse(it, MediaKind.MANGA) }

    private suspend fun paged(first: String, map: (JsonElement) -> MalEntry?): List<MalEntry> {
        val out = ArrayList<MalEntry>()
        var url: String? = first
        while (url != null) {
            val j = http.get(url) { bearerAuth(tokens.accessToken()) }.jsonOrThrow("MAL")
            j["data"].list.mapNotNullTo(out, map)
            url = j["paging"]["next"].str
        }
        return out
    }

    private fun parse(item: JsonElement, kind: MediaKind): MalEntry? {
        val n = item["node"]
        val s = item["list_status"]
        val start = n["start_season"]
        return MalEntry(
            kind = kind,
            malId = n["id"].long ?: return null,
            title = n["title"].str ?: return null,
            titleEn = n["alternative_titles"]["en"].str?.takeIf { it.isNotBlank() },
            titleJa = n["alternative_titles"]["ja"].str?.takeIf { it.isNotBlank() },
            mediaType = n["media_type"].str,
            numEpisodes = n["num_episodes"].long?.toInt()?.takeIf { it > 0 },
            numChapters = n["num_chapters"].long?.toInt()?.takeIf { it > 0 },
            numVolumes = n["num_volumes"].long?.toInt()?.takeIf { it > 0 },
            averageEpisodeSec = n["average_episode_duration"].long?.toInt()?.takeIf { it > 0 },
            imageUrl = n["main_picture"]["large"].str ?: n["main_picture"]["medium"].str,
            startSeason = start["year"].long?.let { "$it/${start["season"].str ?: ""}" },
            genres = n["genres"].list.mapNotNull { it["name"].str },
            status = status(s["status"].str, kind),
            score = s["score"].long?.toInt() ?: 0,
            progressEpisodes = s["num_episodes_watched"].long?.toInt() ?: 0,
            progressChapters = s["num_chapters_read"].long?.toInt() ?: 0,
            progressVolumes = s["num_volumes_read"].long?.toInt() ?: 0,
            isRepeating = (s["is_rewatching"].bool ?: s["is_rereading"].bool) ?: false,
            startDate = s["start_date"].str,
            finishDate = s["finish_date"].str,
            updatedAtMs = s["updated_at"].str?.let { kotlin.time.Instant.parse(it).toEpochMilliseconds() } ?: 0,
        )
    }

    private fun status(s: String?, kind: MediaKind) = when (s) {
        "watching" -> MalListStatus.WATCHING
        "reading" -> MalListStatus.READING
        "completed" -> MalListStatus.COMPLETED
        "on_hold" -> MalListStatus.ON_HOLD
        "dropped" -> MalListStatus.DROPPED
        "plan_to_read" -> MalListStatus.PLAN_TO_READ
        else -> if (kind == MediaKind.ANIME) MalListStatus.PLAN_TO_WATCH else MalListStatus.PLAN_TO_READ
    }

    companion object {
        const val BASE = "https://api.myanimelist.net/v2"
    }
}
