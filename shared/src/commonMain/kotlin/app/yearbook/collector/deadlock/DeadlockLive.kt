package app.yearbook.collector.deadlock

import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json

/** Что сейчас происходит в игре по console.log (параметр запуска -condebug). */
data class DlLogState(val matchId: Long, val startedAtMs: Long, val ended: Boolean)

/**
 * Разбор console.log Deadlock. Формат строк Valve не документирует — опираемся на устойчивые маркеры:
 * `Lobby <id> for Match <id> created`, `OnGameStateChanged: PostGame`, `Lobby … for Match … destroyed`, `Map: "dl_hideout"`.
 */
class DeadlockLogTracker(private val year: () -> Int, private val toUtcMs: (year: Int, month: Int, day: Int, h: Int, m: Int, s: Int) -> Long) {
    var state: DlLogState? = null
        private set

    /** true — состояние изменилось. */
    fun feed(line: String): Boolean {
        val before = state
        val m = CREATED.find(line)
        when {
            m != null -> state = DlLogState(m.groupValues[1].toLong(), time(line) ?: 0, ended = false)
            "OnGameStateChanged: PostGame" in line || DESTROYED.containsMatchIn(line) -> state = state?.copy(ended = true)
            HIDEOUT in line -> if (state?.ended == false) state = state?.copy(ended = true)
        }
        return state != before
    }

    private fun time(line: String): Long? {
        val t = TIME.find(line) ?: return null
        val (mo, d, h, mi, s) = t.destructured
        return toUtcMs(year(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
    }

    companion object {
        private val CREATED = Regex("""Lobby \d+ for Match (\d+) created""")
        private val DESTROYED = Regex("""Lobby \d+ for Match \d+ destroyed""")
        private const val HIDEOUT = "Map: \"dl_hideout\""
        private val TIME = Regex("""^(\d{2})/(\d{2}) (\d{2}):(\d{2}):(\d{2})""")
    }
}

/** Игрок в идущем матче по трансляции. Команды в игре — 2 (Янтарь) и 3 (Сапфир). */
data class LivePlayer(
    val slot: Int, val accountId: Long, val name: String, val team: Int, val heroId: Int,
    val netWorth: Int, val kills: Int, val deaths: Int, val assists: Int, val level: Int,
)

sealed interface LiveEvent {
    data class Status(val message: String) : LiveEvent
    data class Players(val players: List<LivePlayer>, val tick: Int) : LiveEvent
    data class Failed(val message: String) : LiveEvent
}

/** Опыт игрока на герое и встречи с вами — для карточки матча. */
data class LiveExtra(val badge: Int?, val heroMatches: Int, val heroWins: Int, val withYou: Int, val againstYou: Int)

/**
 * Живые данные матча через deadlock-api.com: сервис подключается к трансляции матча (как зритель в игре)
 * и отдаёт строки SQL-запроса по сущностям потоком SSE. Без ключа — 6 подключений к новым матчам в час с IP;
 * повторное подключение к тому же матчу в течение часа берётся из кэша.
 */
class DeadlockLive(private val http: HttpClient, private val nowMs: () -> Long) {
    private val base = "https://api.deadlock-api.com"

    private suspend fun broadcastUrl(matchId: Long): String? = runCatching {
        Json.parseToJsonElement(http.get("$base/v1/matches/live/urls").bodyAsText()).list
            .firstOrNull { it["match_id"].long == matchId }?.get("broadcast_url").str
    }.getOrNull()

    fun stream(matchId: Long): Flow<LiveEvent> = flow {
        emit(LiveEvent.Status("Подключаемся к трансляции матча…"))
        val url = broadcastUrl(matchId)
        val latest = LinkedHashMap<Int, LivePlayer>()
        var lastEmit = 0L
        var lastTick = 0
        var dirty = false
        var failed: String? = null
        var lastStatus: String? = null
        http.prepareGet("$base/v1/matches/demo/live/query") {
            if (url != null) parameter("broadcast_url", url) else parameter("match_id", matchId)
            parameter("query", QUERY)
            timeout { requestTimeoutMillis = Long.MAX_VALUE; socketTimeoutMillis = 180_000 }
        }.execute { resp ->
            if (resp.status.value !in 200..299) {
                failed = when (resp.status.value) {
                    429 -> "Сервис трансляций перегружен — попробуйте позже"
                    else -> "deadlock-api.com: ${resp.status.value}"
                }
                return@execute
            }
            val ch = resp.bodyAsChannel()
            var event = "message"
            while (true) {
                val line = ch.readUTF8Line() ?: break
                when {
                    line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                    line.startsWith("data:") -> {
                        val data = line.removePrefix("data:").trim()
                        when (event) {
                            "status" -> runCatching { Json.parseToJsonElement(data)["message"].str }.getOrNull()?.let {
                                val text = if ("not started" in it || "not ready" in it) "Ждём, пока Valve начнёт трансляцию матча (задержка ~1–2 мин)…" else it
                                if (text != lastStatus) { lastStatus = text; emit(LiveEvent.Status(text)) }
                            }
                            "error" -> {
                                val msg = runCatching { Json.parseToJsonElement(data)["error"].str }.getOrNull() ?: data
                                failed = if ("never started" in msg) "Valve не запустил трансляцию этого матча — так бывает; живых данных не будет" else msg.take(200)
                            }
                            "end" -> Unit
                            else -> parseRow(data)?.let { p ->
                                latest[p.slot] = p
                                lastTick = maxOf(lastTick, (Json.parseToJsonElement(data)["tick"].long ?: 0).toInt())
                                dirty = true
                            }
                        }
                    }
                    line.isEmpty() -> {
                        event = "message"
                        val now = nowMs()
                        if (dirty && now - lastEmit > 1_000) {
                            emit(LiveEvent.Players(latest.values.filter { it.team == 2 || it.team == 3 }, lastTick))
                            lastEmit = now; dirty = false
                        }
                    }
                }
            }
        }
        if (dirty) emit(LiveEvent.Players(latest.values.filter { it.team == 2 || it.team == 3 }, lastTick))
        failed?.let { emit(LiveEvent.Failed(it)) }
    }

    companion object {
        private const val STEAM64 = 76561197960265728L
        val QUERY = """SELECT tick, entity_index, "m_steamID" AS steam, "m_iszPlayerName" AS name, "m_iTeamNum" AS team,
            |"m_PlayerDataGlobal__m_nHeroID" AS hero, "m_PlayerDataGlobal__m_iGoldNetWorth" AS nw, "m_PlayerDataGlobal__m_iPlayerKills" AS k,
            |"m_PlayerDataGlobal__m_iDeaths" AS d, "m_PlayerDataGlobal__m_iPlayerAssists" AS a, "m_PlayerDataGlobal__m_iLevel" AS lvl
            |FROM CCitadelPlayerController""".trimMargin().replace("\n", " ")

        fun parseRow(data: String): LivePlayer? = runCatching {
            val j = Json.parseToJsonElement(data)
            val steam = j["steam"].long ?: return null
            LivePlayer(
                (j["entity_index"].long ?: return null).toInt(), if (steam > STEAM64) steam - STEAM64 else steam, j["name"].str.orEmpty(),
                (j["team"].long ?: 0).toInt(), (j["hero"].long ?: 0).toInt(), (j["nw"].long ?: 0).toInt(),
                (j["k"].long ?: 0).toInt(), (j["d"].long ?: 0).toInt(), (j["a"].long ?: 0).toInt(), (j["lvl"].long ?: 0).toInt(),
            )
        }.getOrNull()
    }
}
