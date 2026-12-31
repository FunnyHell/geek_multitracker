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

    private class Active(val sessionId: String, var lastSeen: Long, var activeMs: Long, var lastTick: Long, val isGame: Boolean = true)

    private val active = HashMap<String, Active>()
    /** Найденная игра по ключу распознавания. Сбрасывается при любом изменении `game`: игру могли удалить или слить с другой. */
    private val gameIds = HashMap<String, String>()
    private var gamesVersion: Long = -1
    private var recognizer: GameRecognizer = GameRecognizer(emptyList(), probe::steamInstall)
    private var rulesVersion: Long = -1

    /** Приложение, выбранное пользователем на ПК (tracked_app с package_name = "exe:<имя.exe>"). */
    private class DesktopApp(val id: String, val label: String, val gameId: String?, val habitId: String?)
    private var apps: Map<String, DesktopApp> = emptyMap()
    private var appsVersion: Long = -1

    /** Есть ли сейчас запущенная игра (для адаптивных интервалов других коллекторов). */
    val gameRunning: Boolean get() = active.values.any { it.isGame }

    override fun interval(state: HostState): Duration = if (active.isNotEmpty()) 15.seconds else 10.seconds

    override suspend fun start() {
        ingest.recoverOpenSessions(setOf(SessionSource.PROCESS))
    }

    override suspend fun collect() = tick(probe.snapshot())

    fun tick(snapshot: ProcessSnapshot) {
        reloadRulesIfChanged()
        reloadAppsIfChanged()
        forgetGamesIfChanged()
        val now = nowMs()
        val seen = ArrayList<Seen>()
        for (g in recognizer.recognize(snapshot)) seen += Seen(g.stableKey, g.pids) {
            val gameId = g.gameId ?: gameIds.getOrPut(g.stableKey) { ingest.ensureGame(g.key) }
            ingest.openSession(SessionKind.GAME, SessionSource.PROCESS, now, gameId = gameId, rawLabel = g.label)
        }
        if (apps.isNotEmpty()) {
            val gamePids = seen.flatMapTo(HashSet()) { it.pids }
            val known = seen.mapTo(HashSet()) { it.key }
            snapshot.processes.groupBy { it.name.lowercase() }.forEach { (exe, procs) ->
                val app = apps[exe] ?: return@forEach
                val pids = procs.mapTo(HashSet()) { it.pid }
                // Игра, выбранная вручную: ключ — id игры, так что пресет и ручной выбор не дают двух сессий.
                val key = app.gameId ?: "app:${app.id}"
                if (key in known) return@forEach
                // Игру уже узнали сами (пресет, Steam): ручной выбор той же игры не должен посчитать её дважды.
                if (app.gameId != null && pids.any { it in gamePids }) return@forEach
                known += key
                seen += Seen(key, pids, isGame = app.gameId != null) {
                    when {
                        app.gameId != null -> ingest.openSession(SessionKind.GAME, SessionSource.PROCESS, now, gameId = app.gameId, rawLabel = app.label)
                        app.habitId != null -> ingest.openSession(SessionKind.HABIT, SessionSource.PROCESS, now, habitId = app.habitId, rawLabel = app.label)
                        else -> ingest.openSession(SessionKind.APP, SessionSource.PROCESS, now, appId = app.id, rawLabel = app.label)
                    }
                }
            }
        }
        val seenKeys = HashSet<String>()
        for (g in seen) {
            val key = g.key
            seenKeys += key
            val a = active[key]
            if (a == null) {
                active[key] = Active(g.open(), now, 0, now, g.isGame)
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

    private class Seen(val key: String, val pids: Set<Long>, val isGame: Boolean = true, val open: () -> String)

    private fun forgetGamesIfChanged() {
        val version = sql.query("SELECT COALESCE(MAX(updated_at), 0) + COUNT(*) FROM game") { it.long(0) ?: 0L }.first()
        if (version == gamesVersion) return
        gamesVersion = version
        gameIds.clear()
    }

    private fun reloadAppsIfChanged() {
        val version = sql.query("SELECT COALESCE(MAX(updated_at), 0) + COUNT(*) FROM tracked_app") { it.long(0) ?: 0L }.first()
        if (version == appsVersion) return
        appsVersion = version
        apps = sql.query(
            "SELECT id, package_name, label, game_id, habit_id FROM tracked_app " +
                "WHERE is_enabled = 1 AND is_deleted = 0 AND package_name LIKE '${DESKTOP_PREFIX}%'",
        ) { it.string(1)!!.removePrefix(DESKTOP_PREFIX).lowercase() to DesktopApp(it.string(0)!!, it.string(2)!!, it.string(3), it.string(4)) }
            .toMap() - Presets.GENERIC_LAUNCHER
    }

    companion object {
        /** tracked_app.package_name для ПК-приложений: "exe:obsidian.exe" (на Android — имя пакета). */
        const val DESKTOP_PREFIX = "exe:"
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
        recognizer = GameRecognizer(rules, probe::steamInstall)
    }
}
