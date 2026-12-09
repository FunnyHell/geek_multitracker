package app.yearbook.collector.movies

import app.yearbook.collector.metadata.MetaCache
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.double
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

data class TmdbHit(val id: Long, val tv: Boolean, val title: String, val originalTitle: String?, val year: Int?, val posterUrl: String?, val overview: String?)

data class Person(val name: String, val role: String?, val photoUrl: String?)

data class Season(val number: Int, val name: String, val episodes: Int, val airDate: String?, val posterUrl: String?)

data class MovieDetails(
    val id: Long,
    val tv: Boolean,
    val title: String,
    val originalTitle: String?,
    val tagline: String?,
    val overview: String?,
    val posterUrl: String?,
    val backdropUrl: String?,
    val year: Int?,
    val releaseDate: String?,
    val endDate: String?,
    val status: String?,
    val genres: List<String>,
    val runtimeMin: Int?,
    val episodes: Int?,
    val seasons: List<Season>,
    val rating: Double?,
    val votes: Long?,
    val countries: List<String>,
    val directors: List<String>,
    val cast: List<Person>,
    val trailerUrl: String?,
    val imdbId: String?,
    /** Где смотреть (TMDB/JustWatch, регион RU → US). */
    val providers: List<String>,
    val homepage: String?,
)

/**
 * Каталог фильмов и сериалов TMDB. Ключ — v3 api_key или v4 токен (начинается с «eyJ»): берётся у [key]
 * при каждом запросе, так что смена ключа в настройках подхватывается сразу. Ответы кэшируются на неделю.
 */
class TmdbCatalog(private val http: HttpClient, private val cache: MetaCache, private val key: () -> String?) {

    val available: Boolean get() = key() != null

    private suspend fun api(path: String, vararg params: Pair<String, Any?>): JsonElement? {
        val k = key() ?: error("нет ключа TMDB — укажите его в Настройках → Интеграции")
        return cache.json("tmdb", path + params.joinToString("") { "|${it.first}=${it.second}" }, MetaCache.WEEK) {
            val r = http.get("https://api.themoviedb.org/3$path") {
                if (k.startsWith("eyJ")) header("Authorization", "Bearer $k") else parameter("api_key", k)
                params.forEach { (n, v) -> if (v != null) parameter(n, v) }
            }
            when {
                r.status == HttpStatusCode.NotFound -> null
                r.status == HttpStatusCode.Unauthorized -> error("TMDB отклонил ключ")
                r.status.value !in 200..299 -> error("TMDB: ${r.status.value}")
                else -> Json.parseToJsonElement(r.bodyAsText())
            }
        }
    }

    private fun img(path: String?, size: String = "w500") = path?.let { "https://image.tmdb.org/t/p/$size$it" }

    suspend fun search(query: String): List<TmdbHit> =
        api("/search/multi", "query" to query, "language" to "ru-RU", "include_adult" to false)?.get("results").list
            .filter { it["media_type"].str == "movie" || it["media_type"].str == "tv" }
            .map {
                val tv = it["media_type"].str == "tv"
                TmdbHit(
                    it["id"].long ?: 0, tv, (if (tv) it["name"] else it["title"]).str.orEmpty(),
                    (if (tv) it["original_name"] else it["original_title"]).str,
                    (if (tv) it["first_air_date"] else it["release_date"]).str?.take(4)?.toIntOrNull(),
                    img(it["poster_path"].str, "w185"), it["overview"].str,
                )
            }

    suspend fun details(id: Long, tv: Boolean): MovieDetails? {
        val kind = if (tv) "tv" else "movie"
        val d = api("/$kind/$id", "language" to "ru-RU", "append_to_response" to "credits,videos,external_ids,watch/providers") ?: return null
        // Русского трейлера часто нет — тогда английский.
        val videos = d["videos"]["results"].list.ifEmpty {
            api("/$kind/$id/videos")?.get("results").list
        }
        val trailer = videos.firstOrNull { it["site"].str == "YouTube" && it["type"].str == "Trailer" } ?: videos.firstOrNull { it["site"].str == "YouTube" }
        val providers = d["watch/providers"]["results"].let { r -> r["RU"].takeIf { it != null } ?: r["US"] }
            ?.let { p -> (p["flatrate"].list + p["rent"].list + p["buy"].list).mapNotNull { it["provider_name"].str }.distinct() }.orEmpty()
        val crew = d["credits"]["crew"].list
        val directors = if (tv) d["created_by"].list.mapNotNull { it["name"].str }
        else crew.filter { it["job"].str == "Director" }.mapNotNull { it["name"].str }
        val release = (if (tv) d["first_air_date"] else d["release_date"]).str?.ifBlank { null }
        return MovieDetails(
            id = id,
            tv = tv,
            title = (if (tv) d["name"] else d["title"]).str.orEmpty(),
            originalTitle = (if (tv) d["original_name"] else d["original_title"]).str,
            tagline = d["tagline"].str?.ifBlank { null },
            overview = d["overview"].str?.ifBlank { null },
            posterUrl = img(d["poster_path"].str),
            backdropUrl = img(d["backdrop_path"].str, "w1280"),
            year = release?.take(4)?.toIntOrNull(),
            releaseDate = release,
            endDate = if (tv) d["last_air_date"].str else null,
            status = d["status"].str?.let { s ->
                when (s) {
                    "Released" -> "Вышел"; "Ended" -> "Завершён"; "Returning Series" -> "Продолжается"; "Canceled" -> "Закрыт"
                    "In Production" -> "В производстве"; "Post Production" -> "Постпродакшн"; "Planned" -> "Запланирован"; else -> s
                }
            },
            genres = d["genres"].list.mapNotNull { it["name"].str },
            runtimeMin = if (tv) d["episode_run_time"].list.firstOrNull()?.long?.toInt() ?: d["last_episode_to_air"]["runtime"].long?.toInt()
            else d["runtime"].long?.toInt()?.takeIf { it > 0 },
            episodes = if (tv) d["number_of_episodes"].long?.toInt() else null,
            seasons = d["seasons"].list.map {
                Season((it["season_number"].long ?: 0).toInt(), it["name"].str.orEmpty(), (it["episode_count"].long ?: 0).toInt(), it["air_date"].str, img(it["poster_path"].str, "w185"))
            }.filter { it.number > 0 },
            rating = d["vote_average"].double?.takeIf { it > 0 },
            votes = d["vote_count"].long,
            countries = d["production_countries"].list.mapNotNull { it["name"].str },
            directors = directors,
            cast = d["credits"]["cast"].list.take(12).map { Person(it["name"].str.orEmpty(), it["character"].str, img(it["profile_path"].str, "w185")) },
            trailerUrl = trailer?.get("key").str?.let { "https://www.youtube.com/watch?v=$it" },
            imdbId = d["external_ids"]["imdb_id"].str ?: d["imdb_id"].str,
            providers = providers,
            homepage = d["homepage"].str?.ifBlank { null },
        )
    }

    /** Популярное сейчас — для пустого экрана раздела. */
    suspend fun trending(): List<TmdbHit> =
        api("/trending/all/week", "language" to "ru-RU")?.get("results").list
            .filter { it["media_type"].str == "movie" || it["media_type"].str == "tv" }
            .map {
                val tv = it["media_type"].str == "tv"
                TmdbHit(
                    it["id"].long ?: 0, tv, (if (tv) it["name"] else it["title"]).str.orEmpty(), null,
                    (if (tv) it["first_air_date"] else it["release_date"]).str?.take(4)?.toIntOrNull(), img(it["poster_path"].str, "w185"), null,
                )
            }
}
