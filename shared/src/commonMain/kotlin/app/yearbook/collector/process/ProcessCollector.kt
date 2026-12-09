package app.yearbook.collector.process

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.domain.GameMatchKind
import app.yearbook.domain.GamePlatform
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Коллектор процессов и окон (десктоп). Превращает последовательность снимков в сессии:
 *  - игра появилась → открыть сессию; пропала → ждать [graceMs] (перезапуск через лаунчер, смена exe),
 *    затем закрыть по последнему моменту, когда её видели;
 *  - active_ms растёт, только пока окно игры в фокусе и пользователь не AFK;
 *  - пульс в session_heartbeat позволяет корректно закрыть сессию после сбоя или выключения ПК.
 */
class ProcessCollector(
    private val probe: ProcessProbe,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
    private val graceMs: Long = 90_000,
    private val afkMs: Long = 5 * 60_000,
    private val maxTickGapMs: Long = 60_000,
) : ActivityCollector {

    override val id = "process"
    override val kind = CollectorKind.LOCAL_OBSERVE

    private class Active(val sessionId: String, var lastSeen: Long, var activeMs: Long, var lastTick: Long)

    private val active = HashMap<String, Active>()
    private val gameIds = HashMap<String, String>()
    private var recognizer: GameRecognizer = GameRecognizer(emptyList(), probe::steamLibrary)
    private var rulesVersion: Long = -1

    /** Есть ли сейчас запущенная игра (для адаптивных интервалов других коллекторов). */
    val gameRunning: Boolean get() = active.isNotEmpty()

    override fun interval(state: HostState): Duration = if (active.isNotEmpty()) 15.seconds else 10.seconds

    override suspend fun start() {
        ingest.recoverOpenSessions(setOf(SessionSource.PROCESS))
    }

    override suspend fun collect() = tick(probe.snapshot())

    fun tick(snapshot: ProcessSnapshot) {
        reloadRulesIfChanged()
        val now = nowMs()
        val seen = recognizer.recognize(snapshot)
        val seenKeys = HashSet<String>()
        for (g in seen) {
            val key = g.stableKey
            seenKeys += key
            val a = active[key]
            if (a == null) {
                val gameId = g.gameId ?: gameIds.getOrPut(key) { ingest.ensureGame(g.key) }
                val sessionId = ingest.openSession(SessionKind.GAME, SessionSource.PROCESS, now, gameId = gameId, rawLabel = g.label)
                active[key] = Active(sessionId, now, 0, now)
                continue
            }
            val focused = snapshot.foregroundPid?.let { it in g.pids } ?: false
            val idle = (snapshot.idleMs ?: 0) >= afkMs
            if (focused && !idle) a.activeMs += (now - a.lastTick).coerceIn(0, maxTickGapMs)
            a.lastSeen = now
            a.lastTick = now
            ingest.heartbeat(a.sessionId, now, a.activeMs)
        }
        val gone = active.filterKeys { it !in seenKeys }
        for ((key, a) in gone) {
            if (now - a.lastSeen >= graceMs) {
                ingest.closeSession(a.sessionId, a.lastSeen, a.activeMs)
                active.remove(key)
            }
        }
    }

    override suspend fun stop() {
        for (a in active.values) ingest.closeSession(a.sessionId, a.lastSeen, a.activeMs)
        active.clear()
    }

    /** Правила перечитываются, только если таблица game_rule менялась (по максимальному updated_at). */
    private fun reloadRulesIfChanged() {
        val version = sql.query("SELECT COALESCE(MAX(updated_at), 0) + COUNT(*) FROM game_rule") { it.long(0) ?: 0L }.first()
        if (version == rulesVersion) return
        rulesVersion = version
        val rules = sql.query(
            "SELECT id, priority, match_kind, pattern, title_regex, game_id, platform, is_ignore FROM game_rule " +
                "WHERE is_enabled = 1 AND is_deleted = 0",
        ) {
            GameRule(
                id = it.string(0)!!, priority = it.long(1)!!.toInt(), kind = GameMatchKind.valueOf(it.string(2)!!),
                pattern = it.string(3)!!, titleRegex = it.string(4), gameId = it.string(5),
                platform = it.string(6)?.let(GamePlatform::valueOf) ?: GamePlatform.PC, isIgnore = it.long(7) == 1L,
            )
        }.filter { runCatching { it.compiledPattern; it.compiledTitle }.isSuccess }
        recognizer = GameRecognizer(rules, probe::steamLibrary)
    }
}
