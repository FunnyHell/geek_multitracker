package app.yearbook.social

import app.yearbook.account.AccountService
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.Ranked
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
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

/**
 * Строка топа в профиле: игра, артист, тайтл… [count] — прослушивания, серии и т. п.
 * [ref] — глобальная ссылка, по которой страницу можно открыть и у друга: `steam:<appid>`, `game:<id>`,
 * `spotify:<id>`, `mal:<ANIME|MANGA>:<id>`, `tmdb:<MOVIE|TV>:<id>`. Нет ссылки — откроется поиск по названию.
 */
data class ProfileItem(val name: String, val ms: Long, val count: Int = 0, val image: String? = null, val ref: String? = null)

/** Что за позиция топа — для поиска глобальной ссылки. */
enum class RefKind { GAME, ARTIST, MEDIA, WATCH }

/** Глобальные ссылки на позиции топов по локальной БД (id строк → Steam/Spotify/MAL/TMDB). */
class ProfileRefs(private val sql: SqlPort) {
    fun ref(kind: RefKind, id: String): String? = runCatching {
        when (kind) {
            RefKind.GAME -> sql.queryOne("SELECT steam_app_id FROM game WHERE id = ?", listOf(id)) { it.long(0) }?.let { "steam:$it" } ?: "game:$id"
            RefKind.ARTIST -> sql.queryOne("SELECT spotify_id FROM artist WHERE id = ?", listOf(id)) { it.string(0) }?.takeIf { !it.startsWith(app.yearbook.collector.youtube.YtMusicMatcher.DEEZER) }?.let { "spotify:$it" }
            RefKind.MEDIA -> sql.queryOne("SELECT kind, mal_id FROM mal_media WHERE id = ?", listOf(id)) { "mal:${it.string(0)}:${it.long(1)}" }
            RefKind.WATCH -> sql.queryOne("SELECT kind, tmdb_id FROM watch_item WHERE id = ?", listOf(id)) { "tmdb:${it.string(0)}:${it.long(1)}" }
        }
    }.getOrNull()
}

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
    val gameGenres: List<ProfileItem> = emptyList(),
    val musicGenres: List<ProfileItem> = emptyList(),
    val animeGenres: List<ProfileItem> = emptyList(),
    /** Время по часам суток (24 значения, сумма за период) — без дат. */
    val hours: List<Long> = emptyList(),
    /** По дням недели, пн…вс. */
    val weekdays: List<Long> = emptyList(),
    /** Итог по месяцам: ключ year*100+month. */
    val months: Map<Int, Long> = emptyMap(),
    /** Самая длинная серия дней подряд с активностью. */
    val longestStreak: Int = 0,
    val peakDayMs: Long = 0,
) {
    val musicMs: Long get() = byCategory[ActivityCategory.MUSIC] ?: 0
    val gamesMs: Long get() = byCategory[ActivityCategory.GAMES] ?: 0

    companion object {
        const val TOP = 15

        fun from(label: String, s: PeriodStats, refs: ProfileRefs? = null): ProfilePeriod {
            fun List<Ranked>.items(n: Int = TOP, kind: RefKind? = null) =
                take(n).map { ProfileItem(it.name, it.valueMs, it.count, it.imageUrl, kind?.let { k -> refs?.ref(k, it.id) }) }
            return ProfilePeriod(
            label = label,
            totalMs = s.totalTrackedMs,
            activeDays = s.byDay.count { it.value > 0 },
            byCategory = s.totalsByCategory.filterValues { it > 0 },
            games = s.topGames.items(kind = RefKind.GAME),
            artists = (s.topArtists.map { it to true } + s.topYtmArtists.map { it to false }).sortedByDescending { it.first.valueMs }
                .distinctBy { it.first.name.lowercase() }.take(TOP)
                .map { (r, spotify) -> ProfileItem(r.name, r.valueMs, r.count, r.imageUrl, if (spotify) refs?.ref(RefKind.ARTIST, r.id) else null) },
            tracks = s.topTracks.items(10),
            anime = s.topAnime.items(kind = RefKind.MEDIA),
            manga = s.topManga.items(kind = RefKind.MEDIA),
            watched = s.topWatched.items(kind = RefKind.WATCH),
            plays = s.playCount + s.ytmPlays,
            animeEpisodes = s.animeEpisodes,
            mangaChapters = s.mangaChapters,
            gameGenres = s.gameGenres.items(8),
            musicGenres = s.musicGenres.items(8),
            animeGenres = s.animeGenres.items(8),
            hours = List(24) { h -> s.heatmap.sumOf { it[h] } },
            weekdays = s.heatmap.map { it.sum() },
            months = s.byDay.entries.groupBy { (d, _) -> Calendar.fromEpochDay(d).let { it.year * 100 + it.month } }
                .mapValues { (_, v) -> v.sumOf { it.value } }.filterValues { it > 0 },
            longestStreak = longestStreak(s.byDay),
            peakDayMs = s.peakDay?.second ?: 0,
            )
        }

        fun longestStreak(byDay: Map<Long, Long>): Int {
            var best = 0; var run = 0; var prev = Long.MIN_VALUE
            for (d in byDay.filterValues { it > 0 }.keys.sorted()) {
                run = if (d == prev + 1) run + 1 else 1
                best = maxOf(best, run); prev = d
            }
            return best
        }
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
            ProfileItem(it["n"].str.orEmpty(), it["ms"].long ?: 0, (it["c"].long ?: 0).toInt(), it["img"].str, it["r"].str)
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
            gameGenres = items(p["gameGenres"]), musicGenres = items(p["musicGenres"]), animeGenres = items(p["animeGenres"]),
            hours = p["hours"].list.map { it.long ?: 0 },
            weekdays = p["weekdays"].list.map { it.long ?: 0 },
            months = (p["months"] as? JsonObject).orEmpty().mapNotNull { (k, v) -> k.toIntOrNull()?.let { m -> v.long?.let { m to it } } }.toMap(),
            longestStreak = (p["longestStreak"].long ?: 0).toInt(),
            peakDayMs = p["peakDayMs"].long ?: 0,
        )

        private fun List<ProfileItem>.json(): JsonArray = buildJsonArray {
            forEach { i -> add(buildJsonObject { put("n", i.name); put("ms", i.ms); if (i.count > 0) put("c", i.count); i.image?.let { put("img", it) }; i.ref?.let { put("r", it) } }) }
        }

        private fun ProfilePeriod.json() = buildJsonObject {
            put("label", label); put("totalMs", totalMs); put("activeDays", activeDays)
            put("byCategory", JsonObject(byCategory.entries.associate { (k, v) -> k.name to JsonPrimitive(v) }))
            put("games", games.json()); put("artists", artists.json()); put("tracks", tracks.json())
            put("anime", anime.json()); put("manga", manga.json()); put("watched", watched.json())
            put("plays", plays); put("animeEpisodes", animeEpisodes); put("mangaChapters", mangaChapters)
            put("gameGenres", gameGenres.json()); put("musicGenres", musicGenres.json()); put("animeGenres", animeGenres.json())
            put("hours", JsonArray(hours.map { JsonPrimitive(it) })); put("weekdays", JsonArray(weekdays.map { JsonPrimitive(it) }))
            put("months", JsonObject(months.entries.associate { (k, v) -> k.toString() to JsonPrimitive(v) }))
            put("longestStreak", longestStreak); put("peakDayMs", peakDayMs)
        }
    }
}

/** Общее у двоих: имя и время каждого. Сравнение по имени без регистра и знаков препинания. */
data class CommonItem(val name: String, val mineMs: Long, val theirsMs: Long, val ref: String? = null)

fun commonItems(mine: List<ProfileItem>, theirs: List<ProfileItem>): List<CommonItem> {
    fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val other = theirs.associateBy { key(it.name) }
    return mine.mapNotNull { m -> other[key(m.name)]?.let { CommonItem(m.name, m.ms, it.ms, m.ref ?: it.ref) } }
        .sortedByDescending { minOf(it.mineMs, it.theirsMs) }
}

/**
 * Совместимость вкусов 0..1: доли времени в двух топах, сумма минимумов по общим позициям.
 * 1 — одинаковые топы в одинаковых пропорциях, 0 — ничего общего.
 */
fun tasteMatch(a: List<ProfileItem>, b: List<ProfileItem>): Double? {
    fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    fun shares(l: List<ProfileItem>): Map<String, Double> {
        val total = l.sumOf { it.ms }.takeIf { it > 0 } ?: return emptyMap()
        return l.groupBy { key(it.name) }.mapValues { (_, v) -> v.sumOf { it.ms }.toDouble() / total }
    }
    val sa = shares(a); val sb = shares(b)
    if (sa.isEmpty() || sb.isEmpty()) return null
    return sa.entries.sumOf { (k, v) -> minOf(v, sb[k] ?: 0.0) }
}

/** Совместимость по разделам и общая (среднее по разделам, где есть данные у обоих). */
data class TasteMatch(val byTopic: List<Pair<String, Double>>, val overall: Double?)

fun tasteMatch(mine: ProfilePeriod, theirs: ProfilePeriod): TasteMatch {
    val topics = listOf(
        "Игры" to tasteMatch(mine.games, theirs.games),
        "Жанры игр" to tasteMatch(mine.gameGenres, theirs.gameGenres),
        "Артисты" to tasteMatch(mine.artists, theirs.artists),
        "Жанры музыки" to tasteMatch(mine.musicGenres, theirs.musicGenres),
        "Аниме" to tasteMatch(mine.anime, theirs.anime),
        "Жанры аниме" to tasteMatch(mine.animeGenres, theirs.animeGenres),
        "Фильмы и сериалы" to tasteMatch(mine.watched, theirs.watched),
    ).mapNotNull { (t, v) -> v?.let { t to it } }
    return TasteMatch(topics, topics.takeIf { it.isNotEmpty() }?.map { it.second }?.average())
}

/** Строка «кто больше»: значения и как показать. */
data class Duel(val title: String, val mine: Long, val theirs: Long, val isTime: Boolean)

fun duels(m: ProfilePeriod, t: ProfilePeriod): List<Duel> = allDuels(m, t).filter { it.mine > 0 || it.theirs > 0 }

/** Все метрики, включая нулевые у обоих. */
fun allDuels(m: ProfilePeriod, t: ProfilePeriod): List<Duel> = listOf(
    Duel("Всего", m.totalMs, t.totalMs, true),
    Duel("Активных дней", m.activeDays.toLong(), t.activeDays.toLong(), false),
    Duel("Серия дней подряд", m.longestStreak.toLong(), t.longestStreak.toLong(), false),
    Duel("Рекорд за день", m.peakDayMs, t.peakDayMs, true),
    Duel("Игры", m.gamesMs, t.gamesMs, true),
    Duel("Музыка", m.musicMs, t.musicMs, true),
    Duel("Прослушиваний", m.plays.toLong(), t.plays.toLong(), false),
    Duel("Серий аниме", m.animeEpisodes.toLong(), t.animeEpisodes.toLong(), false),
    Duel("Глав манги", m.mangaChapters.toLong(), t.mangaChapters.toLong(), false),
    Duel("Фильмы и сериалы", m.byCategory[ActivityCategory.MOVIES] ?: 0, t.byCategory[ActivityCategory.MOVIES] ?: 0, true),
)

/** Пик активности: час суток с наибольшим временем, null — данных нет. */
fun peakHour(hours: List<Long>): Int? = hours.withIndex().maxByOrNull { it.value }?.takeIf { it.value > 0 }?.index

/** Что посоветует друг: его топ, которого нет у вас. */
fun suggestions(mine: List<ProfileItem>, theirs: List<ProfileItem>, n: Int = 5): List<ProfileItem> {
    fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val have = mine.mapTo(HashSet()) { key(it.name) }
    return theirs.filter { key(it.name) !in have }.take(n)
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

    /** Показать друзьям, чем занят сейчас; null — убрать. Сервер забывает это сам через несколько минут. */
    suspend fun putNow(state: NowState?) {
        if (state == null) account.authed(HttpMethod.Delete, "/v1/now") else account.authed(HttpMethod.Put, "/v1/now", state.toJson())
    }

    /** Чем сейчас заняты друзья. */
    suspend fun friendsNow(): List<FriendNow> = FriendNow.parse(account.authed(HttpMethod.Get, "/v1/now"))

    companion object {
        /** Делиться ли профилем с друзьями: по умолчанию нет. */
        const val SHARE = "social.share"
        const val PUBLISHED_AT = "social.published_at"
    }
}

/** Позиция, которая есть в топах у нескольких участников: время каждого. */
data class GroupItem(val name: String, val ref: String?, val byUser: Map<String, Long>)

/** Общее в компании: позиции из топов хотя бы двух участников, сначала те, что у большего числа. */
fun groupCommon(profiles: Map<String, ProfilePeriod>, select: (ProfilePeriod) -> List<ProfileItem>): List<GroupItem> {
    fun key(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    val byKey = LinkedHashMap<String, Triple<String, String?, MutableMap<String, Long>>>()
    for ((user, p) in profiles) for (i in select(p)) {
        val e = byKey.getOrPut(key(i.name)) { Triple(i.name, i.ref, LinkedHashMap()) }
        e.third[user] = (e.third[user] ?: 0L) + i.ms
        if (e.second == null && i.ref != null) byKey[key(i.name)] = Triple(e.first, i.ref, e.third)
    }
    return byKey.values.filter { it.third.size >= 2 }
        .map { GroupItem(it.first, it.second, it.third) }
        .sortedWith(compareByDescending<GroupItem> { it.byUser.size }.thenByDescending { it.byUser.values.sum() })
}

/** Попарная совместимость вкусов (общая) для всех пар участников. */
fun matchMatrix(profiles: Map<String, ProfilePeriod>): Map<Pair<String, String>, Double> {
    val users = profiles.keys.toList()
    val out = LinkedHashMap<Pair<String, String>, Double>()
    for (i in users.indices) for (j in i + 1 until users.size) {
        tasteMatch(profiles.getValue(users[i]), profiles.getValue(users[j])).overall?.let { out[users[i] to users[j]] = it }
    }
    return out
}
