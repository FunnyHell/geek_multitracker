package app.yearbook.collector.youtube

import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.core.Ids
import app.yearbook.core.WallClock
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sync.SyncWriter
import kotlinx.serialization.json.Json

/** YT — обычный YouTube, YTM — YouTube Music. */
enum class YtSource { YT, YTM }

data class YtEntry(val source: YtSource, val videoId: String?, val title: String, val channel: String?, val at: Long, val durationSec: Int?)

/**
 * Просмотры YouTube. Источники: импорт Google Takeout (вся история, без длительности), заголовки окон браузера
 * на ПК и медиасессии на Android (с длительностью: сколько реально играло).
 */
class YouTubeStore(private val sql: SqlPort, private val writer: SyncWriter, private val clock: WallClock) {

    fun record(entries: List<YtEntry>, origin: String): Int {
        if (entries.isEmpty()) return 0
        var n = 0
        writer.write {
            for (e in entries) {
                val id = Ids.v5("yt:${e.source}:${e.videoId ?: e.title}:${e.at / 1000}")
                val exists = sql.query("SELECT 1 FROM yt_watch WHERE id = ?", listOf(id)) { 1 }.isNotEmpty()
                if (exists) continue
                upsert(
                    "yt_watch",
                    mapOf(
                        "id" to id, "source" to e.source.name, "video_id" to e.videoId, "title" to e.title, "channel" to e.channel,
                        "watched_at" to e.at, "duration_sec" to e.durationSec?.toLong(), "utc_offset_min" to clock.utcOffsetMinutes(e.at).toLong(),
                        "origin" to origin,
                    ),
                )
                n++
            }
        }
        return n
    }

    /** Импорт `Takeout/YouTube и YouTube Music/история/watch-history.json` (или английский вариант). */
    fun importTakeout(json: String): Int = record(Takeout.parse(json), "TAKEOUT")

    fun count(): Long = sql.query("SELECT COUNT(*) FROM yt_watch WHERE is_deleted = 0") { it.long(0) ?: 0 }.firstOrNull() ?: 0
}

object Takeout {
    private val PREFIXES = listOf("Watched ", "Вы посмотрели ", "Просмотрено: ", "Listened to ", "Вы прослушали ")

    fun parse(json: String): List<YtEntry> = Json.parseToJsonElement(json).list.mapNotNull { e ->
        val products = e["products"].list.mapNotNull { it.str }
        val header = e["header"].str.orEmpty()
        val music = "YouTube Music" in products || header == "YouTube Music"
        val rawTitle = e["title"].str ?: return@mapNotNull null
        val url = e["titleUrl"].str
        // Удалённые ролики и рекламные показы — без ссылки на видео.
        if (url == null || e["details"].list.any { d -> d["name"].str.orEmpty().contains("Ads", true) || d["name"].str.orEmpty().contains("Реклам", true) }) {
            return@mapNotNull null
        }
        val title = PREFIXES.firstOrNull { rawTitle.startsWith(it) }?.let { rawTitle.removePrefix(it) } ?: rawTitle
        val at = iso(e["time"].str ?: return@mapNotNull null) ?: return@mapNotNull null
        YtEntry(
            if (music) YtSource.YTM else YtSource.YT, url.substringAfter("v=", "").substringBefore('&').ifBlank { null },
            title, e["subtitles"].list.firstOrNull()?.get("name").str?.removeSuffix(" - Topic"), at, null,
        )
    }

    /** ISO-8601 в UTC: 2024-01-31T12:34:56.789Z. */
    fun iso(s: String): Long? {
        val m = Regex("""^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2}):(\d{2})(?:\.(\d+))?Z$""").find(s) ?: return null
        val g = m.groupValues
        val ms = g[7].padEnd(3, '0').take(3).ifBlank { "0" }.toLong()
        return Calendar.startOfDayUtc(CivilDate(g[1].toInt(), g[2].toInt(), g[3].toInt()), 0) +
            (g[4].toLong() * 3600 + g[5].toLong() * 60 + g[6].toLong()) * 1000 + ms
    }
}

/**
 * Живой трекинг «что играет сейчас»: вызывающий сообщает текущее (или null), трекер сам режет на просмотры.
 * Просмотр короче 20 с не записывается (пролистывание), длиннее 4 ч обрезается (забытая вкладка).
 */
class PlaybackTracker(private val store: YouTubeStore, private val origin: String, private val nowMs: () -> Long) {
    private data class Current(val source: YtSource, val title: String, val channel: String?, val videoId: String?, val since: Long)

    private var current: Current? = null

    fun onPlaying(source: YtSource, title: String, channel: String? = null, videoId: String? = null) {
        val c = current
        if (c != null && c.source == source && c.title == title) return
        flush()
        current = Current(source, title, channel, videoId, nowMs())
    }

    fun onStopped() = flush()

    private fun flush() {
        val c = current ?: return
        current = null
        val sec = ((nowMs() - c.since) / 1000).toInt()
        if (sec < 20) return
        runCatching { store.record(listOf(YtEntry(c.source, c.videoId, c.title, c.channel, c.since, minOf(sec, 4 * 3600))), origin) }
    }
}

/** Заголовки окон браузеров на ПК: «Название - YouTube», «Трек - YouTube Music», «(3) Название - YouTube». */
object BrowserTitles {
    private val BROWSERS = setOf(
        "chrome", "msedge", "firefox", "opera", "opera_gx", "brave", "vivaldi", "browser", "yandex", "chromium", "librewolf",
        "floorp", "arc", "thorium", "zen", "waterfox", "mercury", "palemoon", "seamonkey", "iridium", "ungoogled-chromium",
    )
    private val COUNTER = Regex("""^\(\d+\)\s*""")
    /** «Трек | YouTube Music», «Ролик - YouTube», дальше — необязательное « - Имя браузера» (любого). */
    private val TITLE = Regex("""^(.+?)\s+[-|—–•]\s+YouTube( Music)?(?:\s+[-—–]\s+[^|]+)?$""")

    fun isBrowser(process: String): Boolean {
        val p = process.lowercase().removeSuffix(".exe")
        return p in BROWSERS || "browser" in p
    }

    fun parse(windowTitle: String): Pair<YtSource, String>? {
        val m = TITLE.matchEntire(windowTitle.trim()) ?: return null
        val name = m.groupValues[1].replace(COUNTER, "").trim().takeIf { it.isNotBlank() } ?: return null
        return (if (m.groupValues[2].isNotEmpty()) YtSource.YTM else YtSource.YT) to name
    }
}
