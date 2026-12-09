package app.yearbook.collector.metadata

import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.bool
import app.yearbook.net.double
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Карточка игры. Наград у этих API нет: показываем оценки (Metacritic, отзывы Steam, RAWG). */
data class GameInfo(
    val title: String,
    val imageUrl: String?,
    val description: String?,
    val platforms: List<String>,
    val genres: List<String>,
    val features: List<String>,
    val developers: List<String>,
    val publishers: List<String>,
    val releaseDate: String?,
    val ratings: List<Pair<String, String>>,
    val achievements: Int?,
    val storeUrl: String?,
    val source: String,
)

/**
 * Карточки игр: Steam Store (без ключа, на русском) для игр со steam_app_id, иначе RAWG (если есть ключ),
 * иначе — то, что уже есть в локальном каталоге. Ответы кэшируются в metadata_cache на неделю.
 */
class GameCatalog(
    private val http: HttpClient,
    private val sql: SqlPort,
    private val rawgKey: () -> String?,
    private val nowMs: () -> Long,
) {
    private class Row(val title: String, val platform: String, val steamAppId: Long?, val rawgId: Long?, val cover: String?, val year: Long?, val dev: String?)

    suspend fun details(gameId: String): GameInfo? {
        val g = sql.queryOne(
            "SELECT title, platform, steam_app_id, rawg_id, cover_url, release_year, developer FROM game WHERE id = ?", listOf(gameId),
        ) { Row(it.string(0)!!, it.string(1)!!, it.long(2), it.long(3), it.string(4), it.long(5), it.string(6)) } ?: return null
        val genres = sql.query(
            "SELECT gn.name FROM game_genre l JOIN genre gn ON gn.id = l.genre_id WHERE l.game_id = ? AND l.is_deleted = 0", listOf(gameId),
        ) { it.string(0)!! }
        g.steamAppId?.let { id -> runCatching { return steam(id) } }
        val key = rawgKey()
        if (key != null) runCatching { rawg(key, g.rawgId, g.title)?.let { return it } }
        return GameInfo(
            g.title, g.cover, null, listOf(platformName(g.platform)), genres, emptyList(), listOfNotNull(g.dev), emptyList(),
            g.year?.toString(), emptyList(), null, null, "локальный каталог",
        )
    }

    private suspend fun cached(key: String, load: suspend () -> JsonElement): JsonElement {
        val c = sql.queryOne(
            "SELECT payload, fetched_at FROM metadata_cache WHERE provider = 'game-card' AND cache_key = ?", listOf(key),
        ) { it.bytes(0)!!.decodeToString() to it.long(1)!! }
        if (c != null && nowMs() - c.second < WEEK) return Json.parseToJsonElement(c.first)
        return load().also {
            sql.execute(
                "INSERT INTO metadata_cache(provider, cache_key, payload, fetched_at) VALUES ('game-card', ?, ?, ?) " +
                    "ON CONFLICT(provider, cache_key) DO UPDATE SET payload = excluded.payload, fetched_at = excluded.fetched_at",
                listOf(key, it.toString().encodeToByteArray(), nowMs()),
            )
        }
    }

    private suspend fun steam(appId: Long): GameInfo {
        val root = cached("steam:$appId") {
            http.get("https://store.steampowered.com/api/appdetails") {
                parameter("appids", appId); parameter("l", "russian"); parameter("cc", "us")
            }.jsonOrThrow("Steam Store")
        }
        val d = root[appId.toString()]["data"]
        if (root[appId.toString()]["success"].bool != true || d == null) error("Нет в магазине Steam")
        val p = d["platforms"]
        return GameInfo(
            title = d["name"].str ?: "",
            imageUrl = d["header_image"].str,
            description = d["short_description"].str?.let(::stripHtml),
            platforms = listOfNotNull("Windows".takeIf { p["windows"].bool == true }, "macOS".takeIf { p["mac"].bool == true }, "Linux / Steam Deck".takeIf { p["linux"].bool == true }),
            genres = d["genres"].list.mapNotNull { it["description"].str },
            features = d["categories"].list.mapNotNull { it["description"].str }.take(8),
            developers = d["developers"].list.mapNotNull { it.str },
            publishers = d["publishers"].list.mapNotNull { it.str },
            releaseDate = d["release_date"]["date"].str,
            ratings = listOfNotNull(
                d["metacritic"]["score"].long?.let { "Metacritic" to "$it / 100" },
                d["recommendations"]["total"].long?.let { "Обзоры Steam" to "$it" },
            ),
            achievements = d["achievements"]["total"].long?.toInt(),
            storeUrl = "https://store.steampowered.com/app/$appId",
            source = "Steam Store",
        )
    }

    private suspend fun rawg(key: String, rawgId: Long?, title: String): GameInfo? {
        val id = rawgId ?: run {
            val j = http.get("https://api.rawg.io/api/games") { parameter("key", key); parameter("search", title); parameter("page_size", 5) }.jsonOrThrow("RAWG")
            MetadataMatch.best(title, j["results"].list) { it["name"].str }?.get("id").long
        } ?: return null
        val d = cached("rawg:$id") { http.get("https://api.rawg.io/api/games/$id") { parameter("key", key) }.jsonOrThrow("RAWG") }
        return GameInfo(
            title = d["name"].str ?: title,
            imageUrl = d["background_image"].str,
            description = d["description_raw"].str?.take(1200),
            platforms = d["platforms"].list.mapNotNull { it["platform"]["name"].str },
            genres = d["genres"].list.mapNotNull { it["name"].str },
            features = d["tags"].list.mapNotNull { it["name"].str }.take(8),
            developers = d["developers"].list.mapNotNull { it["name"].str },
            publishers = d["publishers"].list.mapNotNull { it["name"].str },
            releaseDate = d["released"].str,
            ratings = listOfNotNull(
                d["metacritic"].long?.let { "Metacritic" to "$it / 100" },
                d["rating"].double?.takeIf { it > 0 }?.let { "RAWG" to "${(it * 10).toLong() / 10.0} / 5 (${d["ratings_count"].long ?: 0})" },
                d["esrb_rating"]["name"].str?.let { "ESRB" to it },
            ),
            achievements = d["achievements_count"].long?.toInt()?.takeIf { it > 0 },
            storeUrl = d["slug"].str?.let { "https://rawg.io/games/$it" },
            source = "RAWG",
        )
    }

    companion object {
        private const val WEEK = 7 * 86_400_000L
        private fun stripHtml(s: String) = s.replace(Regex("<[^>]+>"), "").replace("&quot;", "\"").replace("&amp;", "&").trim()
        fun platformName(p: String) = when (p) {
            "PC" -> "ПК"; "ANDROID" -> "Android"; "PS2" -> "PlayStation 2"; "PS3" -> "PlayStation 3"; "SWITCH" -> "Nintendo Switch"
            else -> p
        }
    }
}
