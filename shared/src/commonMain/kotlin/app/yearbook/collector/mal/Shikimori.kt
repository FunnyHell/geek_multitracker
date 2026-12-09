package app.yearbook.collector.mal

import app.yearbook.collector.metadata.MetaCache
import app.yearbook.domain.MediaKind
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json

/** Тайтл Shikimori: id совпадает с номером на MAL, есть русское название. */
data class ShikiHit(val kind: MediaKind, val malId: Long, val russian: String?, val name: String, val imageUrl: String?, val year: Int?)

/**
 * Shikimori — русская база аниме и манги на тех же id, что и MAL. Используется для поиска по русским названиям
 * (MAL их не знает) и для подписи русских названий. Ключ не нужен.
 */
class Shikimori(private val http: HttpClient, private val cache: MetaCache) {
    private val base = "https://shikimori.io"

    suspend fun search(kind: MediaKind, query: String): List<ShikiHit> {
        val path = if (kind == MediaKind.ANIME) "animes" else "mangas"
        val j = cache.json("shikimori", "$path|${query.trim().lowercase()}", MetaCache.WEEK) {
            val r = http.get("$base/api/$path") { parameter("search", query.trim()); parameter("limit", 10) }
            if (r.status.value !in 200..299) error("Shikimori: ${r.status.value}")
            Json.parseToJsonElement(r.bodyAsText())
        }
        return j.list.mapNotNull {
            ShikiHit(
                kind, it["id"].long ?: return@mapNotNull null, it["russian"].str?.ifBlank { null }, it["name"].str.orEmpty(),
                it["image"]["preview"].str?.let { p -> base + p.substringBefore('?') },
                it["aired_on"].str?.take(4)?.toIntOrNull(),
            )
        }
    }

    companion object {
        fun hasCyrillic(s: String) = s.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
    }
}
