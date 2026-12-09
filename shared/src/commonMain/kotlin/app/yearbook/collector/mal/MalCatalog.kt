package app.yearbook.collector.mal

import app.yearbook.net.bool
import kotlinx.coroutines.withTimeout
import io.ktor.http.contentType
import io.ktor.http.ContentType
import io.ktor.client.request.setBody
import io.ktor.client.request.post
import app.yearbook.auth.TokenManager
import app.yearbook.domain.MediaKind
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.double
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.http.encodeURLParameter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Результат поиска по каталогу MAL. */
data class MalSearchHit(
    val kind: MediaKind,
    val malId: Long,
    val title: String,
    val titleEn: String?,
    val imageUrl: String?,
    val mediaType: String?,
    val year: Int?,
    val mean: Double?,
    val units: Int?,
)

/** Связанный тайтл: сиквел, приквел, экранизация, первоисточник, спин-офф… */
data class MalRelated(val kind: MediaKind, val malId: Long, val title: String, val imageUrl: String?, val relation: String)

/** Карточка тайтла. Наград у MAL нет — вместо них оценка, место в рейтинге и популярность. */
data class MalDetails(
    val kind: MediaKind,
    val malId: Long,
    val title: String,
    val titleEn: String?,
    val titleJa: String?,
    val synonyms: List<String>,
    val imageUrl: String?,
    val synopsis: String?,
    val mediaType: String?,
    val status: String?,
    val startDate: String?,
    val endDate: String?,
    val season: String?,
    val mean: Double?,
    val scoredBy: Long?,
    val rank: Long?,
    val popularity: Long?,
    val members: Long?,
    val genres: List<String>,
    /** Студии (аниме) или авторы с ролью (манга). */
    val creators: List<String>,
    /** Журналы публикации (манга). */
    val serialization: List<String>,
    val source: String?,
    val episodes: Int?,
    val episodeSec: Int?,
    val chapters: Int?,
    val volumes: Int?,
    val ageRating: String?,
    val related: List<MalRelated>,
    val recommendations: List<MalRelated>,
    /** Места в рейтингах AniList («#1 по оценкам за всё время») — ближайшее к «наградам», что есть в открытых API. */
    val rankings: List<String> = emptyList(),
)

/**
 * Каталог MAL: поиск и карточки тайтлов. Работает и без входа — по Client ID (заголовок X-MAL-CLIENT-ID);
 * после входа — от имени пользователя. Карточки кэшируются в metadata_cache на неделю.
 */
class MalCatalog(
    private val http: HttpClient,
    private val clientId: String,
    private val tokens: TokenManager?,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
) {
    private suspend fun fetch(url: String): JsonElement {
        val token = tokens?.takeIf { it.hasTokens() }?.accessToken()
        return http.get(url) {
            if (token != null) bearerAuth(token) else header("X-MAL-CLIENT-ID", clientId)
        }.jsonOrThrow("MAL")
    }

    suspend fun search(kind: MediaKind, query: String): List<MalSearchHit> {
        val path = if (kind == MediaKind.ANIME) "anime" else "manga"
        val fields = "alternative_titles,main_picture,media_type,start_date,mean,num_episodes,num_chapters"
        val j = fetch("$BASE/$path?q=${query.trim().take(64).encodeURLParameter()}&limit=25&nsfw=true&fields=$fields")
        return j["data"].list.mapNotNull { item ->
            val n = item["node"]
            MalSearchHit(
                kind, n["id"].long ?: return@mapNotNull null, n["title"].str ?: return@mapNotNull null,
                n["alternative_titles"]["en"].str?.takeIf { it.isNotBlank() },
                n["main_picture"]["medium"].str ?: n["main_picture"]["large"].str,
                n["media_type"].str, n["start_date"].str?.take(4)?.toIntOrNull(), n["mean"].double,
                (if (kind == MediaKind.ANIME) n["num_episodes"].long else n["num_chapters"].long)?.toInt()?.takeIf { it > 0 },
            )
        }
    }

    suspend fun details(kind: MediaKind, malId: Long): MalDetails {
        val key = "${kind.name}:$malId"
        val cached = sql.queryOne(
            "SELECT payload, fetched_at FROM metadata_cache WHERE provider = 'mal' AND cache_key = ?", listOf(key),
        ) { it.bytes(0)!!.decodeToString() to it.long(1)!! }
        val json = if (cached != null && nowMs() - cached.second < WEEK) Json.parseToJsonElement(cached.first) else {
            val path = if (kind == MediaKind.ANIME) "anime" else "manga"
            val common = "id,title,alternative_titles,main_picture,synopsis,media_type,status,start_date,end_date,mean,num_scoring_users," +
                "rank,popularity,num_list_users,genres,related_anime,related_manga,recommendations"
            val specific = if (kind == MediaKind.ANIME) ",num_episodes,average_episode_duration,start_season,source,studios,rating"
            else ",num_chapters,num_volumes,authors{first_name,last_name},serialization{name}"
            fetch("$BASE/$path/$malId?fields=$common$specific").also {
                sql.execute(
                    "INSERT INTO metadata_cache(provider, cache_key, payload, fetched_at) VALUES ('mal', ?, ?, ?) " +
                        "ON CONFLICT(provider, cache_key) DO UPDATE SET payload = excluded.payload, fetched_at = excluded.fetched_at",
                    listOf(key, it.toString().encodeToByteArray(), nowMs()),
                )
            }
        }
        val d = parseDetails(kind, json)
        // API v2 не отдаёт связи между аниме и мангой (related_manga у аниме всегда пуст) — добираем их
        // и «награды» (места в рейтингах) из AniList по тому же MAL id. Недоступен — карточка всё равно работает.
        val extra = runCatching { withTimeout(6_000) { anilist(kind, malId) } }.getOrNull()
        val known = d.related.mapTo(HashSet()) { it.kind to it.malId }
        val merged = d.related.map { r -> r.copy(imageUrl = r.imageUrl ?: extra?.first?.firstOrNull { it.malId == r.malId }?.imageUrl) } +
            extra?.first.orEmpty().filter { (it.kind to it.malId) !in known }
        return d.copy(
            related = merged.map { it.copy(relation = adaptationName(kind, it)) }.sortedBy { relationOrder(it.relation) },
            rankings = extra?.second.orEmpty(),
        )
    }

    /** AniList GraphQL (без ключа): связи тайтла (включая аниме ↔ манга) и места в рейтингах. */
    private suspend fun anilist(kind: MediaKind, malId: Long): Pair<List<MalRelated>, List<String>> {
        val key = "anilist:${kind.name}:$malId"
        val cached = sql.queryOne(
            "SELECT payload, fetched_at FROM metadata_cache WHERE provider = 'mal' AND cache_key = ?", listOf(key),
        ) { it.bytes(0)!!.decodeToString() to it.long(1)!! }
        val json = if (cached != null && nowMs() - cached.second < WEEK) Json.parseToJsonElement(cached.first) else {
            val q = "query(\$id:Int,\$t:MediaType){Media(idMal:\$id,type:\$t){relations{edges{relationType node{idMal type title{romaji} coverImage{medium}}}}" +
                " rankings{rank type allTime year season context format}}}"
            val body = """{"query":"$q","variables":{"id":$malId,"t":"${kind.name}"}}"""
            http.post("https://graphql.anilist.co") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }.jsonOrThrow("AniList").also {
                sql.execute(
                    "INSERT INTO metadata_cache(provider, cache_key, payload, fetched_at) VALUES ('mal', ?, ?, ?) " +
                        "ON CONFLICT(provider, cache_key) DO UPDATE SET payload = excluded.payload, fetched_at = excluded.fetched_at",
                    listOf(key, it.toString().encodeToByteArray(), nowMs()),
                )
            }
        }
        val media = json["data"]["Media"]
        val related = media["relations"]["edges"].list.mapNotNull { e ->
            val n = e["node"]
            val k = when (n["type"].str) { "ANIME" -> MediaKind.ANIME; "MANGA" -> MediaKind.MANGA; else -> return@mapNotNull null }
            MalRelated(
                k, n["idMal"].long ?: return@mapNotNull null, n["title"]["romaji"].str ?: return@mapNotNull null,
                n["coverImage"]["medium"].str, relationName(e["relationType"].str?.lowercase()?.let { if (it == "source") "adaptation" else it }),
            )
        }
        val rankings = media["rankings"].list.mapNotNull { r ->
            val rank = r["rank"].long ?: return@mapNotNull null
            val what = when (r["type"].str) { "RATED" -> "по оценкам"; "POPULAR" -> "по популярности"; else -> return@mapNotNull null }
            val whenText = when {
                r["allTime"].bool == true -> "за всё время"
                r["season"].str != null && r["year"].long != null -> "за ${seasonName(r["season"].str?.lowercase()).lowercase()} ${r["year"].long}"
                r["year"].long != null -> "за ${r["year"].long} год"
                else -> ""
            }
            "#$rank $what $whenText".trim() + (r["format"].str?.takeIf { it != "TV" && it != "MANGA" }?.let { " ($it)" } ?: "")
        }.take(6)
        return related to rankings
    }

    /** «Адаптация» читается по-разному: у аниме манга — первоисточник, у манги аниме — экранизация. */
    private fun adaptationName(page: MediaKind, r: MalRelated): String = when {
        r.relation != relationName("adaptation") -> r.relation
        page == MediaKind.ANIME && r.kind == MediaKind.MANGA -> "Основано на"
        page == MediaKind.MANGA && r.kind == MediaKind.ANIME -> "Экранизация"
        else -> r.relation
    }

    private fun relationOrder(r: String) = listOf("Основано на", "Экранизация", "Приквел", "Сиквел", "Основная история", "Побочная история", "Спин-офф")
        .indexOf(r).let { if (it < 0) 100 else it }

    companion object {
        const val BASE = "https://api.myanimelist.net/v2"
        private const val WEEK = 7 * 86_400_000L

        fun parseDetails(kind: MediaKind, j: JsonElement): MalDetails {
            fun related(arr: JsonElement?, k: MediaKind) = arr.list.mapNotNull { r ->
                val n = r["node"]
                MalRelated(
                    k, n["id"].long ?: return@mapNotNull null, n["title"].str ?: return@mapNotNull null,
                    n["main_picture"]["medium"].str, relationName(r["relation_type"].str),
                )
            }
            val season = j["start_season"].let { s -> s["year"].long?.let { "${seasonName(s["season"].str)} $it".trim() } }
            return MalDetails(
                kind = kind,
                malId = j["id"].long ?: 0,
                title = j["title"].str ?: "",
                titleEn = j["alternative_titles"]["en"].str?.takeIf { it.isNotBlank() },
                titleJa = j["alternative_titles"]["ja"].str?.takeIf { it.isNotBlank() },
                synonyms = j["alternative_titles"]["synonyms"].list.mapNotNull { it.str },
                imageUrl = j["main_picture"]["large"].str ?: j["main_picture"]["medium"].str,
                synopsis = j["synopsis"].str?.takeIf { it.isNotBlank() },
                mediaType = j["media_type"].str,
                status = statusName(j["status"].str),
                startDate = j["start_date"].str,
                endDate = j["end_date"].str,
                season = season,
                mean = j["mean"].double,
                scoredBy = j["num_scoring_users"].long,
                rank = j["rank"].long,
                popularity = j["popularity"].long,
                members = j["num_list_users"].long,
                genres = j["genres"].list.mapNotNull { it["name"].str },
                creators = if (kind == MediaKind.ANIME) j["studios"].list.mapNotNull { it["name"].str }
                else j["authors"].list.mapNotNull { a ->
                    val n = a["node"]
                    val name = listOfNotNull(n["first_name"].str, n["last_name"].str).filter { it.isNotBlank() }.joinToString(" ")
                    name.takeIf { it.isNotBlank() }?.let { it + (a["role"].str?.let { r -> " ($r)" } ?: "") }
                },
                serialization = j["serialization"].list.mapNotNull { it["node"]["name"].str },
                source = sourceName(j["source"].str),
                episodes = j["num_episodes"].long?.toInt()?.takeIf { it > 0 },
                episodeSec = j["average_episode_duration"].long?.toInt()?.takeIf { it > 0 },
                chapters = j["num_chapters"].long?.toInt()?.takeIf { it > 0 },
                volumes = j["num_volumes"].long?.toInt()?.takeIf { it > 0 },
                ageRating = j["rating"].str?.uppercase()?.replace('_', '-'),
                related = related(j["related_anime"], MediaKind.ANIME) + related(j["related_manga"], MediaKind.MANGA),
                recommendations = j["recommendations"].list.mapNotNull { r ->
                    val n = r["node"]
                    MalRelated(kind, n["id"].long ?: return@mapNotNull null, n["title"].str ?: return@mapNotNull null, n["main_picture"]["medium"].str, "")
                }.take(12),
            )
        }

        fun relationName(t: String?) = when (t) {
            "sequel" -> "Сиквел"
            "prequel" -> "Приквел"
            "alternative_setting" -> "Другой сеттинг"
            "alternative_version" -> "Альтернативная версия"
            "side_story" -> "Побочная история"
            "parent_story" -> "Основная история"
            "summary" -> "Пересказ"
            "full_story" -> "Полная история"
            "spin_off" -> "Спин-офф"
            "character" -> "Общие персонажи"
            "adaptation" -> "Адаптация"
            "other" -> "Другое"
            else -> t ?: ""
        }

        fun statusName(s: String?) = when (s) {
            "finished_airing" -> "Вышло"
            "currently_airing" -> "Выходит (онгоинг)"
            "not_yet_aired" -> "Анонс"
            "finished" -> "Завершена"
            "currently_publishing" -> "Выходит (онгоинг)"
            "not_yet_published" -> "Анонс"
            "on_hiatus" -> "Заморожена (хиатус)"
            "discontinued" -> "Прекращена"
            else -> s
        }

        fun seasonName(s: String?) = when (s) { "winter" -> "Зима"; "spring" -> "Весна"; "summer" -> "Лето"; "fall" -> "Осень"; else -> "" }

        fun sourceName(s: String?) = when (s) {
            null -> null
            "original" -> "Оригинал"
            "manga" -> "Манга"
            "web_manga" -> "Веб-манга"
            "4_koma_manga" -> "Ёнкома"
            "light_novel" -> "Ранобэ"
            "web_novel" -> "Веб-новелла"
            "novel" -> "Роман"
            "visual_novel" -> "Визуальная новелла"
            "game" -> "Игра"
            "video_game" -> "Видеоигра"
            "card_game" -> "Карточная игра"
            "book", "picture_book" -> "Книга"
            "music" -> "Музыка"
            "radio" -> "Радио"
            "mixed_media" -> "Медиамикс"
            else -> "Другое"
        }
    }
}
