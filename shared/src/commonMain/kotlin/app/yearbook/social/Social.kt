package app.yearbook.social

import app.yearbook.account.AccountService
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.Ranked
import app.yearbook.domain.ActivityCategory
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Строка топа в профиле: игра, артист, тайтл… [count] — прослушивания, серии и т. п. */
data class ProfileItem(val name: String, val ms: Long, val count: Int = 0, val image: String? = null)

/** Сводка за период — всё, что видят друзья. Никаких сырых событий: только итоги и топы. */
data class ProfilePeriod(
    val label: String,
    val totalMs: Long,
    val activeDays: Int,
    val byCategory: Map<ActivityCategory, Long>,
    val games: List<ProfileItem>,
    val artists: List<ProfileItem>,
    val tracks: List<ProfileItem>,
    val anime: List<ProfileItem>,
    val manga: List<ProfileItem>,
    val watched: List<ProfileItem>,
    val plays: Int,
    val animeEpisodes: Int,
    val mangaChapters: Int,
) {
    companion object {
        const val TOP = 15

        private fun List<Ranked>.items(n: Int = TOP) = take(n).map { ProfileItem(it.name, it.valueMs, it.count, it.imageUrl) }

        fun from(label: String, s: PeriodStats) = ProfilePeriod(
            label = label,
            totalMs = s.totalTrackedMs,
            activeDays = s.byDay.count { it.value > 0 },
            byCategory = s.totalsByCategory.filterValues { it > 0 },
            games = s.topGames.items(),
            artists = (s.topArtists + s.topYtmArtists).sortedByDescending { it.valueMs }.distinctBy { it.name.lowercase() }.items(),
            tracks = s.topTracks.items(10),
            anime = s.topAnime.items(),
            manga = s.topManga.items(),
            watched = s.topWatched.items(),
            plays = s.playCount + s.ytmPlays,
            animeEpisodes = s.animeEpisodes,
            mangaChapters = s.mangaChapters,
        )
    }
}

/** Опубликованный профиль. Ключи периодов: [YEAR] и [MONTH] (текущие). */
data class SharedProfile(val nick: String, val updatedAt: Long, val periods: Map<String, ProfilePeriod>, val allTimeGames: List<ProfileItem>) {

    fun toJson(): String = buildJsonObject {
        put("v", 1)
        put("nick", nick)
        put("updatedAt", updatedAt)
        put("periods", JsonObject(periods.mapValues { (_, p) -> p.json() }))
        put("allTimeGames", allTimeGames.json())
    }.toString()

    companion object {
        const val YEAR = "year"
        const val MONTH = "month"

        fun parse(text: String): SharedProfile {
            val o = Json.parseToJsonElement(text)
            val periods = (o["periods"] as? JsonObject).orEmpty().mapValues { (_, p) -> period(p) }
            return SharedProfile(o["nick"].str.orEmpty(), o["updatedAt"].long ?: 0, periods, items(o["allTimeGames"]))
        }

        private fun items(e: JsonElement?) = e.list.map {
            ProfileItem(it["n"].str.orEmpty(), it["ms"].long ?: 0, (it["c"].long ?: 0).toInt(), it["img"].str)
        }

        private fun period(p: JsonElement) = ProfilePeriod(
            label = p["label"].str.orEmpty(),
            totalMs = p["totalMs"].long ?: 0,
            activeDays = (p["activeDays"].long ?: 0).toInt(),
            byCategory = (p["byCategory"] as? JsonObject).orEmpty().mapNotNull { (k, v) ->
                ActivityCategory.entries.firstOrNull { it.name == k }?.let { c -> v.long?.let { c to it } }
            }.toMap(),
            games = items(p["games"]), artists = items(p["artists"]), tracks = items(p["tracks"]),
            anime = items(p["anime"]), manga = items(p["manga"]), watched = items(p["watched"]),
            plays = (p["plays"].long ?: 0).toInt(),
            animeEpisodes = (p["animeEpisodes"].long ?: 0).toInt(),
            mangaChapters = (p["mangaChapters"].long ?: 0).toInt(),
        )

        private fun List<ProfileItem>.json(): JsonArray = buildJsonArray {
            forEach { i -> add(buildJsonObject { put("n", i.name); put("ms", i.ms); if (i.count > 0) put("c", i.count); i.image?.let { put("img", it) } }) }
        }

        private fun ProfilePeriod.json() = buildJsonObject {
            put("label", label); put("totalMs", totalMs); put("activeDays", activeDays)
            put("byCategory", JsonObject(byCategory.entries.associate { (k, v) -> k.name to JsonPrimitive(v) }))
            put("games", games.json()); put("artists", artists.json()); put("tracks", tracks.json())
            put("anime", anime.json()); put("manga", manga.json()); put("watched", watched.json())
            put("plays", plays); put("animeEpisodes", animeEpisodes); put("mangaChapters", mangaChapters)
        }
    }
}

/** Общее у двоих: имя и время каждого. Сравнение по имени без регистра и знаков препинания. */
data class CommonItem(val name: String, val mineMs: Long, val theirsMs: Long)

fun commonItems(mine: List<ProfileItem>, theirs: List<ProfileItem>): List<CommonItem> {
    fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val other = theirs.associateBy { key(it.name) }
    return mine.mapNotNull { m -> other[key(m.name)]?.let { CommonItem(m.name, m.ms, it.ms) } }
        .sortedByDescending { minOf(it.mineMs, it.theirsMs) }
}

enum class FriendStatus { FRIEND, INCOMING, OUTGOING }

data class Friend(val nick: String, val status: FriendStatus, val since: Long, val profileUpdatedAt: Long?)

/**
 * Друзья на своём сервере. Дружба взаимная (заявка → подтверждение); профиль видят только друзья,
 * и публикуется он, только если пользователь включил «Делиться с друзьями».
 */
class SocialService(private val account: AccountService) {

    val available: Boolean get() = account.loggedIn

    private fun path(nick: String) = nick.trim().encodeURLPathPart()

    private fun status(s: String?) = when (s) {
        "friend" -> FriendStatus.FRIEND
        "incoming" -> FriendStatus.INCOMING
        else -> FriendStatus.OUTGOING
    }

    suspend fun friends(): List<Friend> = Json.parseToJsonElement(account.authed(HttpMethod.Get, "/v1/friends")).list.map {
        Friend(it["nick"].str.orEmpty(), status(it["status"].str), it["since"].long ?: 0, it["profileUpdatedAt"].long)
    }

    /** Заявка по нику; если он уже звал вас — сразу дружба. */
    suspend fun add(nick: String): FriendStatus {
        val body = buildJsonObject { put("nick", nick.trim()) }.toString()
        return status(Json.parseToJsonElement(account.authed(HttpMethod.Post, "/v1/friends", body))["status"].str)
    }

    suspend fun accept(nick: String) { account.authed(HttpMethod.Post, "/v1/friends/${path(nick)}/accept") }

    /** Удалить из друзей, отклонить или отозвать заявку. */
    suspend fun remove(nick: String) { account.authed(HttpMethod.Delete, "/v1/friends/${path(nick)}") }

    suspend fun profile(nick: String): SharedProfile = SharedProfile.parse(account.authed(HttpMethod.Get, "/v1/friends/${path(nick)}/profile"))

    suspend fun publish(p: SharedProfile) { account.authed(HttpMethod.Put, "/v1/profile", p.toJson()) }

    suspend fun unpublish() { account.authed(HttpMethod.Delete, "/v1/profile") }

    companion object {
        /** Делиться ли профилем с друзьями: по умолчанию нет. */
        const val SHARE = "social.share"
        const val PUBLISHED_AT = "social.published_at"
    }
}
