package app.yearbook.social

import app.yearbook.Settings
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Игра или трек в «Сейчас». [by] — исполнитель, [ref] — ссылка как в [ProfileItem], [elapsedMs] — сколько уже длится.
 * Длительность, а не время начала: часы у друзей могут идти по-разному.
 */
data class NowItem(val name: String, val by: String? = null, val ref: String? = null, val elapsedMs: Long = 0)

/** Чем занят человек прямо сейчас. Игра и музыка — одновременно: одно не отменяет другого. */
data class NowState(val game: NowItem? = null, val music: NowItem? = null) {
    val isEmpty: Boolean get() = game == null && music == null

    fun toJson(): String = buildJsonObject {
        fun item(i: NowItem) = buildJsonObject {
            put("n", i.name.take(MAX_TEXT)); i.by?.let { put("by", it.take(MAX_TEXT)) }; i.ref?.let { put("r", it) }; put("ms", i.elapsedMs)
        }
        game?.let { put("game", item(it)) }
        music?.let { put("music", item(it)) }
    }.toString()

    companion object {
        /** Сервер принимает до 2 КБ; название длиннее всё равно не поместится в строку. */
        const val MAX_TEXT = 150

        fun parse(e: JsonElement?, ageMs: Long): NowState {
            fun item(i: JsonElement?) = i.takeIf { it != null && it != JsonNull }?.let {
                val name = it["n"].str?.take(MAX_TEXT)?.ifBlank { null } ?: return@let null
                NowItem(name, it["by"].str?.take(MAX_TEXT), it["r"].str, (it["ms"].long ?: 0).coerceAtLeast(0) + ageMs)
            }
            return NowState(item(e["game"]), item(e["music"]))
        }
    }
}

data class FriendNow(val nick: String, val state: NowState) {
    companion object {
        fun parse(text: String): List<FriendNow> = Json.parseToJsonElement(text).list
            .map { FriendNow(it["nick"].str.orEmpty(), NowState.parse(it["now"], it["ageMs"].long ?: 0)) }
            .filter { it.nick.isNotEmpty() && !it.state.isEmpty }
    }
}

/**
 * Рассказывает друзьям, во что вы играете и что слушаете. Работает в демоне на ПК: он единственный видит это сразу.
 *
 * Выключено по умолчанию, игры и музыка — отдельными переключателями. Сервер видит состояние открыто, как и профиль
 * (своему серверу и так доверяют ники и статистику), зато хранит его только в памяти несколько минут.
 * Нечего показывать или всё выключили — состояние убирается сразу.
 */
class NowPublisher(
    private val sql: SqlPort,
    private val settings: Settings,
    private val deviceId: String,
    private val nowMs: () -> Long,
    private val available: () -> Boolean,
    private val send: suspend (NowState?) -> Unit,
) {
    private data class Track(val name: String, val by: String?, val since: Long)

    private val tracks = HashMap<String, Track>()
    private val lock = kotlinx.coroutines.sync.Mutex()
    /** Что друзья видят сейчас (без учёта длительности) и когда отправляли. */
    private var sent: NowState? = null
    private var triedAt = 0L
    private var failed = false

    /** Плеер [source] играет трек; null — остановился. Зовётся из разных задач при каждом опросе плеера. */
    suspend fun music(source: String, name: String?, by: String? = null) {
        lock.lock()
        try {
            val cur = tracks[source]
            if (name.isNullOrBlank()) tracks.remove(source)
            else if (cur?.name != name || (cur.by != null && by != null && cur.by != by)) tracks[source] = Track(name, by, nowMs())
            else if (cur.by == null && by != null) tracks[source] = cur.copy(by = by)
        } finally {
            lock.unlock()
        }
    }

    /** Игра, открытая на этом устройстве. Пульс свежий — иначе это сессия, которую не закрыли после сбоя. */
    private fun game(now: Long): NowItem? = sql.queryOne(
        "SELECT g.id, g.title, g.steam_app_id, s.started_at FROM activity_session s " +
            "JOIN session_heartbeat h ON h.session_id = s.id JOIN game g ON g.id = s.game_id " +
            "WHERE s.ended_at IS NULL AND s.is_deleted = 0 AND s.device_id = ? AND s.kind = 'GAME' AND g.is_hidden = 0 AND h.last_seen_at > ? " +
            "ORDER BY s.started_at DESC LIMIT 1",
        listOf(deviceId, now - STALE_MS),
    ) { NowItem(it.string(1)!!, ref = it.long(2)?.let { id -> "steam:$id" } ?: "game:${it.string(0)}", elapsedMs = (now - it.long(3)!!).coerceAtLeast(0)) }

    private suspend fun current(now: Long): NowState {
        val track = if (!settings.flag(MUSIC)) null else {
            lock.lock()
            try { tracks.values.maxByOrNull { it.since } } finally { lock.unlock() }
        }
        return NowState(
            game = if (settings.flag(GAMES)) game(now) else null,
            music = track?.let { NowItem(it.name, it.by, elapsedMs = (now - it.since).coerceAtLeast(0)) },
        )
    }

    private fun NowState.timeless() = NowState(game?.copy(elapsedMs = 0), music?.copy(elapsedMs = 0))

    /** Сверить и отправить: сразу, если что-то сменилось, иначе раз в минуту, чтобы сервер не забыл. */
    suspend fun tick() {
        if (!available()) { sent = null; return }
        val now = nowMs()
        val state = current(now)
        if (state.isEmpty) return clear()
        if (state.timeless() == sent && now - triedAt < REFRESH_MS) return
        // Не отправилось (нет сети, старый сервер) — следующая попытка тоже через минуту, а не на каждом шаге.
        if (failed && now - triedAt < REFRESH_MS) return
        triedAt = now
        failed = true
        send(state)
        failed = false
        sent = state.timeless()
    }

    /** Убрать своё состояние с сервера, если оно там есть. */
    suspend fun clear() {
        if (sent == null) return
        send(null)
        sent = null
    }

    companion object {
        /** Показывать друзьям игру и музыку: по умолчанию нет. */
        const val GAMES = "social.now.games"
        const val MUSIC = "social.now.music"
        private const val REFRESH_MS = 60_000L
        private const val STALE_MS = 2 * 60_000L
    }
}
