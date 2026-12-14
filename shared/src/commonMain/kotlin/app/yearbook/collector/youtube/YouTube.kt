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

data class YtEntry(
    val source: YtSource, val videoId: String?, val title: String, val channel: String?, val at: Long, val durationSec: Int?,
    val album: String? = null,
    /** Полная длина трека (durationSec — сколько слушали). */
    val trackSec: Int? = null,
)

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
                val id = id(e)
                val exists = sql.query("SELECT 1 FROM yt_watch WHERE id = ?", listOf(id)) { 1 }.isNotEmpty()
                if (exists) continue
                upsert("yt_watch", row(e, origin))
                n++
            }
        }
        return n
    }

    /** Запись живого просмотра; повторный вызов с тем же началом обновляет её. */
    fun save(e: YtEntry, origin: String) = writer.write { upsert("yt_watch", row(e, origin)) }

    private fun id(e: YtEntry) = Ids.v5("yt:${e.source}:${e.videoId ?: e.title}:${e.at / 1000}")

    private fun row(e: YtEntry, origin: String) = mapOf(
        "id" to id(e), "source" to e.source.name, "video_id" to e.videoId, "title" to e.title, "channel" to e.channel,
        "watched_at" to e.at, "duration_sec" to e.durationSec?.toLong(), "utc_offset_min" to clock.utcOffsetMinutes(e.at).toLong(),
        "origin" to origin, "album" to e.album, "track_sec" to e.trackSec?.toLong(),
    )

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
 * Пауза до 10 минут просмотр не делит: время паузы не считается, запись продолжается.
 */
class PlaybackTracker(private val store: YouTubeStore, private val origin: String, private val nowMs: () -> Long) {
    private data class Current(
        val source: YtSource, val title: String, val channel: String?, val videoId: String?, val album: String?, val trackSec: Int?,
        val startedAt: Long, val playedMs: Long = 0, val since: Long?, val pausedAt: Long = 0,
    )

    private var current: Current? = null

    fun onPlaying(source: YtSource, title: String, channel: String? = null, videoId: String? = null, album: String? = null, trackSec: Int? = null) {
        val now = nowMs()
        val c = current
        // Артист приходит чуть позже названия: дополняем, а не начинаем новую запись.
        if (c != null && c.source == source && c.title == title && (channel == null || c.channel == null || c.channel == channel) &&
            (c.since != null || now - c.pausedAt < RESUME_MS) && !finished(c, now)
        ) {
            current = c.copy(
                channel = channel ?: c.channel, videoId = videoId ?: c.videoId, album = album ?: c.album, trackSec = trackSec ?: c.trackSec, since = c.since ?: now,
            )
            return
        }
        onStopped()
        current = Current(source, title, channel, videoId, album, trackSec, now, since = now)
    }

    /** Трек доиграл (длина известна): дальше это уже повтор, отдельное прослушивание. Запас — на шаг опроса. */
    private fun finished(c: Current, now: Long): Boolean {
        val length = (c.trackSec ?: return false) * 1000L
        if (length < 30_000) return false
        return if (c.since == null) c.playedMs >= length - 10_000 else c.playedMs + (now - c.since) >= length + 15_000
    }

    /** Пауза или конец: записываем сразу — процесс могут закрыть, а продолжение обновит ту же запись. */
    fun onStopped() {
        val c = current ?: return
        val since = c.since ?: return
        val now = nowMs()
        val done = c.copy(playedMs = c.playedMs + (now - since), since = null, pausedAt = now)
        current = done
        val sec = (done.playedMs / 1000).toInt()
        if (sec < 20) return
        runCatching {
            store.save(YtEntry(c.source, c.videoId, c.title, c.channel, c.startedAt, minOf(sec, 4 * 3600), c.album, c.trackSec), origin)
        }
    }

    private companion object {
        const val RESUME_MS = 10 * 60_000L
    }
}

/** Плеер, о котором сообщает система: Windows (то же, что на панели громкости) или MPRIS в Linux. [url] — адрес страницы, если браузер его даёт. */
data class MediaSession(
    val app: String, val title: String, val artist: String?, val album: String?, val lengthSec: Int?, val playing: Boolean, val url: String? = null,
)

data class NowPlaying(val source: YtSource, val title: String, val artist: String?, val album: String?, val trackSec: Int?)

/**
 * Что играет в браузере на ПК. Заголовок вкладки говорит, YouTube это или YouTube Music, но без артиста и паузы;
 * плеер системы — наоборот. Связываем их по названию. Если плеер однажды был на вкладке YouTube Music, его следующие
 * треки считаются тоже: вкладка может быть в фоне, и её заголовка не видно.
 */
class BrowserPlayback {
    private var musicApp: String? = null

    /** [titles] — заголовки окон браузеров, активное первым ([foreground] — оно на переднем плане); [sessions] null — системного плеера нет. */
    fun resolve(titles: List<String>, foreground: Boolean, sessions: List<MediaSession>?): NowPlaying? {
        val tabs = titles.mapIndexedNotNull { i, t -> BrowserTitles.parse(t)?.let { (src, name) -> Triple(i == 0 && foreground, src, name) } }
        for (s in sessions.orEmpty()) {
            val tab = tabs.firstOrNull { same(it.third, s.title) }
            if (tab?.second == YtSource.YTM || (s.url != null && MUSIC_URL in s.url)) musicApp = s.app
            // Плеер браузера перешёл к другому сайту: это видно по чужой вкладке с тем же названием.
            else if (s.app == musicApp && (tab != null || s.url != null || s.artist == null || titles.any { TitleReader.key(s.title) in TitleReader.key(it) })) musicApp = null
        }
        sessions.orEmpty().firstOrNull { it.app == musicApp && it.playing && it.title.isNotBlank() }
            ?.let { return NowPlaying(YtSource.YTM, it.title, it.artist, it.album, it.lengthSec) }
        val hit = tabs.firstOrNull { it.first } ?: tabs.firstOrNull { it.second == YtSource.YTM } ?: return null
        val session = sessions?.firstOrNull { same(hit.third, it.title) } ?: return NowPlaying(hit.second, hit.third, null, null, null)
        return if (session.playing) NowPlaying(hit.second, hit.third, session.artist, session.album, session.lengthSec) else null
    }

    private fun same(a: String, b: String) = TitleReader.key(a) == TitleReader.key(b)

    private companion object {
        const val MUSIC_URL = "://music.youtube.com"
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
