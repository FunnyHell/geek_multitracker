package app.yearbook.collector.metadata

import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * Кэш ответов внешних каталогов (metadata_cache): страницы открываются мгновенно и без лишних запросов к API.
 * Провайдер — имя источника ("deezer", "musicbrainz", "lrclib", "tmdb"…), ключ — запрос. Ошибки сети не кэшируются;
 * «ничего не найдено» кэшируется как JsonNull, чтобы не спрашивать повторно.
 */
class MetaCache(private val sql: SqlPort, private val nowMs: () -> Long) {
    suspend fun json(provider: String, key: String, ttlMs: Long = WEEK, load: suspend () -> JsonElement?): JsonElement? {
        val c = sql.queryOne(
            "SELECT payload, fetched_at FROM metadata_cache WHERE provider = ? AND cache_key = ?", listOf(provider, key),
        ) { it.bytes(0)!!.decodeToString() to it.long(1)!! }
        if (c != null && nowMs() - c.second < ttlMs) return Json.parseToJsonElement(c.first).takeIf { it != JsonNull }
        val fresh = runCatching { load() }.getOrElse { e ->
            // Сеть недоступна — лучше устаревшие данные, чем никаких.
            if (c != null) return Json.parseToJsonElement(c.first).takeIf { it != JsonNull }
            throw e
        }
        sql.execute(
            "INSERT INTO metadata_cache(provider, cache_key, payload, fetched_at) VALUES (?, ?, ?, ?) " +
                "ON CONFLICT(provider, cache_key) DO UPDATE SET payload = excluded.payload, fetched_at = excluded.fetched_at",
            listOf(provider, key, (fresh ?: JsonNull).toString().encodeToByteArray(), nowMs()),
        )
        return fresh
    }

    /** Размер кэша и очистка старых записей (Настройки → «Кэш»). */
    fun sizeBytes(): Long = sql.queryOne("SELECT COALESCE(SUM(length(payload)), 0) FROM metadata_cache", emptyList()) { it.long(0) } ?: 0
    fun clear(olderThanMs: Long = 0) = sql.execute("DELETE FROM metadata_cache WHERE fetched_at < ?", listOf(nowMs() - olderThanMs))

    companion object {
        const val DAY = 86_400_000L
        const val WEEK = 7 * DAY
        const val MONTH = 30 * DAY
    }
}
