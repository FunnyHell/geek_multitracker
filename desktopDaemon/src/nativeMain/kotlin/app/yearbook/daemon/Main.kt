package app.yearbook.daemon

import app.yearbook.log.Log
import app.yearbook.AppGraph
import app.yearbook.DeviceProfile
import app.yearbook.Settings
import app.yearbook.SystemClock
import app.yearbook.collector.CollectorHost
import app.yearbook.collector.HostState
import app.yearbook.collector.process.ProcessCollector
import app.yearbook.collector.process.SynchronizedProbe
import app.yearbook.collector.spotify.SpotifyCollector
import app.yearbook.db.DriverFactory
import app.yearbook.sync.Announcement
import app.yearbook.sync.DeviceRegistry
import app.yearbook.sync.transport.LanDiscovery
import app.yearbook.sync.transport.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import app.yearbook.core.SecureRandom
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Отдельная копия данных (демо, проверка сборки рядом с основной установкой): переменная `YEARBOOK_DATA_DIR`.
 * Такой демон не трогает автозапуск, не открывает порт синхронизации и не объявляет себя в локальной сети.
 */
@OptIn(ExperimentalForeignApi::class)
fun isolatedDataDir(): String? = platform.posix.getenv("YEARBOOK_DATA_DIR")?.toKString()?.takeIf { it.isNotBlank() }

/**
 * Фоновый сервис-коллектор. Живёт в трее, держит БД, коллекторы, синхронизацию и локальный API для UI.
 * Аргументы: `--background` — не открывать окно при старте (автозапуск с ОС).
 */
@OptIn(kotlin.experimental.ExperimentalNativeApi::class)
fun main(args: Array<String>) {
    val host = createNativeHost()
    val lockPath = "${host.dataDir}/daemon.lock"
    val background = "--background" in args
    Log.start(
        host.dataDir, "daemon",
        "демон ${app.yearbook.BuiltInKeys.appVersion ?: "dev"}, ${host.osName()}, pid ${host.currentPid()}" +
            (if (background) ", без окна" else "") + (isolatedDataDir()?.let { ", отдельная копия данных" } ?: ""),
    )
    setUnhandledExceptionHook { Log.fatal("crash", "необработанная ошибка, демон завершается", it) }

    // Единственный экземпляр: если демон уже работает — просто открыть окно.
    host.readFile(lockPath)?.trim()?.split(' ')?.firstOrNull()?.toLongOrNull()?.let { pid ->
        if (pid != host.currentPid() && host.isProcessAlive(pid)) {
            Log.i("app", "демон уже запущен (pid $pid), этот экземпляр выходит")
            if (!background) host.launchUi()
            return
        }
    }

    val graph = AppGraph(
        driver = DriverFactory(host.dataDir).createDriver(),
        clock = SystemClock,
        vault = host.vault(),
        profile = DeviceProfile(host.deviceName(), host.osName(), "desktop", DeviceRegistry.PRIORITY_DESKTOP),
        oauthRedirect = { "http://127.0.0.1:${OAuthLoopback.PORT}/callback/$it" },
    )
    Log.verbose(graph.settings.flag(Settings.LOG_VERBOSE))
    Log.i("app", "база открыта, устройство ${graph.deviceName}")
    val daemon = Daemon(graph, host)
    val token = SecureRandom.nextBytes(24).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    val port = runBlocking { daemon.start(token) }
    host.writeFile(lockPath, "${host.currentPid()} $port $token", private = true)
    Log.i("app", "локальный API на порту $port")
    host.deleteFile("${host.dataDir}/ui.quit")
    daemon.applyAutostart()
    if (!background) host.launchUi()

    host.runTray(daemon::trayState, daemon::onTrayAction)

    Log.i("app", "выход из трея, остановка")
    runBlocking { daemon.stop() }
    host.deleteFile(lockPath)
    Log.i("app", "демон остановлен")
}

class Daemon(val graph: AppGraph, val host: NativeHost) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val sync = SyncCoordinator(graph, host::localIpv4)
    /** Снимки процессов берут сразу три задачи (игры, Spotify, YouTube) из разных потоков. */
    private val probe = SynchronizedProbe(host.processProbe)
    private val processCollector = ProcessCollector(probe, graph.ingest, graph.sql, graph.clock::nowMs)
    private var collectorHost: CollectorHost? = null
    private var ipc: IpcServer? = null
    private var spotifyJob: Job? = null
    var paused = false
        private set

    val status get() = collectorHost?.status?.value.orEmpty()

    suspend fun start(token: String): Int {
        graph.connections.onChanged = ::reloadCollectors
        restartCollectors()
        if (isolatedDataDir() == null) {
            sync.startServer()
            LanDiscovery(Announcement(graph.identity.deviceId, graph.deviceName, Announcement.DEFAULT_SYNC_PORT)).also { d ->
                d.start(scope)
                scope.launch { d.found.collect { (a, h) -> sync.onAnnouncement(a, h) } }
            }
        }
        scope.launch(Dispatchers.IO) {
            delay(30.seconds)
            while (isActive) { runCatching { sync.autoSync(maxAgeMs = 60_000) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("sync", "автосинхронизация", it) }; delay(5.minutes) }
        }
        scope.launch(Dispatchers.IO) {
            delay(1.minutes)
            while (isActive) { runCatching { checkNewApps() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("apps", "поиск новых программ", it) }; delay(30.minutes) }
        }
        scope.launch(Dispatchers.IO) {
            delay(2.minutes)
            while (isActive) { runCatching { checkAppUpdate() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("update", "проверка обновлений", it) }; delay(60.minutes) }
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) { runCatching { graph.nowPublisher.tick() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("now", "«Сейчас» для друзей", it) }; delay(15.seconds) }
        }
        // Переключатель «Подробный журнал» меняет окно; демон подхватывает его сам.
        scope.launch(Dispatchers.IO) {
            while (isActive) { delay(20.seconds); runCatching { Log.verbose(graph.settings.flag(Settings.LOG_VERBOSE)) } }
        }
        val server = IpcServer(this, token)
        ipc = server
        return server.start()
    }

    /** Пересобрать коллекторы после изменения настроек или входа в сервис. */
    fun reloadCollectors() {
        scope.launch { restartCollectors() }
    }

    /** Перезапуски идут строго по очереди: иначе два запроса подряд оставили бы два набора коллекторов. */
    private suspend fun restartCollectors() = collectorsLock.withLock { stopCollectors(); if (!paused) startCollectors() }
    private val collectorsLock = Mutex()

    private fun startCollectors() {
        val collectors = buildList {
            if (graph.settings.flag(Settings.COLLECT_PROCESSES, default = true)) add(processCollector)
            addAll(graph.cloudCollectors())
        }
        Log.i("collect", "сборщики: ${collectors.joinToString { it.id }.ifEmpty { "нет" }}")
        val h = CollectorHost(
            collectors, graph.leases, graph.clock::nowMs, graph.authAlerts,
            onAuthProblem = { host.notify("Нужно войти заново: ${it.service}", "${it.reason.replaceFirstChar { c -> c.uppercase() }}. Нажмите, чтобы открыть Yearbook.") },
        ) {
            HostState(onBattery = false, gameRunning = processCollector.gameRunning)
        }
        h.start(scope)
        collectorHost = h
        collectors.filterIsInstance<SpotifyCollector>().firstOrNull()?.let { watchSpotifyWindow(it) }
        watchYouTube()
    }

    private var youtubeJob: kotlinx.coroutines.Job? = null

    /**
     * YouTube и YouTube Music в браузере: заголовок окна — название активной вкладки, а артиста, длину, паузу и вкладку
     * в фоне даёт медиаплеер Windows (см. [app.yearbook.collector.youtube.BrowserPlayback]).
     */
    private fun watchYouTube() {
        if (!graph.settings.flag(Settings.COLLECT_YOUTUBE, default = true)) return
        val tracker = app.yearbook.collector.youtube.PlaybackTracker(graph.youtube, "WINDOW", graph.clock::nowMs)
        val playback = app.yearbook.collector.youtube.BrowserPlayback()
        youtubeJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    val snap = runCatching { probe.snapshot() }.getOrNull()
                    val browsers = snap?.processes?.filter { app.yearbook.collector.youtube.BrowserTitles.isBrowser(it.name) }?.map { it.pid }?.toSet().orEmpty()
                    val windows = snap?.windows.orEmpty().filter { it.pid in browsers }.sortedByDescending { it.pid == snap?.foregroundPid }
                    val sessions = if (browsers.isEmpty()) emptyList() else runCatching { host.mediaSessions() }.getOrNull()
                    val now = playback.resolve(windows.map { it.title }, browsers.isNotEmpty() && snap?.foregroundPid in browsers, sessions)
                    if (now == null) tracker.onStopped() else tracker.onPlaying(now.source, now.title, now.artist, album = now.album, trackSec = now.trackSec)
                    val track = now?.takeIf { it.source == app.yearbook.collector.youtube.YtSource.YTM }
                    graph.nowPublisher.music("ytm", track?.title, track?.artist)
                    delay(10.seconds)
                }
            } finally {
                tracker.onStopped()
                graph.nowPublisher.music("ytm", null)
            }
        }
    }

    private suspend fun stopCollectors() {
        spotifyJob?.cancel()
        youtubeJob?.cancel()
        collectorHost?.stop()
        collectorHost = null
    }

    /**
     * Мгновенное начало/пауза прослушивания: заголовок окна десктопного Spotify меняется с треком.
     * API вызывается коллектором только при смене трека.
     */
    private fun watchSpotifyWindow(collector: SpotifyCollector) {
        if (!graph.settings.flag(Settings.COLLECT_SPOTIFY_WINDOW, default = true)) return
        spotifyJob = scope.launch(Dispatchers.IO) {
            var last: String? = "\u0000"
            try {
              while (isActive) {
                val snap = runCatching { probe.snapshot() }.getOrNull()
                val pids = snap?.processes?.filter { it.name.equals("Spotify.exe", true) || it.name == "spotify" }?.map { it.pid }?.toSet().orEmpty()
                val title = snap?.windows?.firstOrNull { it.pid in pids && it.title.isNotBlank() }?.title
                if (title != last) {
                    last = title
                    runCatching { collector.onWindowTitle(title) }
                }
                collector.playing.let { graph.nowPublisher.music("spotify", it?.second, it?.first) }
                delay(4.seconds)
              }
            } finally {
                graph.nowPublisher.music("spotify", null)
            }
        }
    }

    fun trayState(): TrayState {
        val timers = runCatching { graph.habits.runningTimers() }.getOrDefault(emptyList())
        val tip = buildString {
            append("Yearbook")
            if (paused) append(" — пауза")
            timers.firstOrNull()?.let { append(" — таймер: ${it.habitName}") }
        }
        return TrayState(tip, paused, timers.size)
    }

    fun onTrayAction(action: TrayAction) {
        when (action) {
            TrayAction.OPEN -> host.launchUi()
            TrayAction.SYNC -> scope.launch(Dispatchers.IO) { runCatching { sync.syncAll() } }
            TrayAction.PAUSE_TOGGLE -> {
                paused = !paused
                Log.i("app", if (paused) "сбор приостановлен из трея" else "сбор возобновлён из трея")
                scope.launch { restartCollectors(); host.updateTray() }
            }
            TrayAction.STOP_TIMERS -> scope.launch { graph.habits.stopAll(); host.updateTray() }
            TrayAction.QUIT -> quit()
        }
    }

    /** Полный выход: демон и окно. Окно следит за файлом ui.quit и закрывается само (штатно, с закрытием БД). */
    fun quit() {
        Log.i("app", "выход по команде")
        host.writeFile("${host.dataDir}/ui.quit", "quit")
        host.stopTray()
    }

    fun applyAutostart() {
        if (isolatedDataDir() != null) return // автозапуск принадлежит основной установке
        host.setAutostart(graph.settings.flag(Settings.AUTOSTART, default = true))
    }

    /**
     * Новые установленные программы → уведомление. Окно при открытии предложит отметить их (игра / привычка / не отслеживать):
     * его список «известных» — [Settings.KNOWN_APPS], демон помнит, о чём уже сообщил, в [Settings.NOTIFIED_APPS].
     */
    private fun checkNewApps() {
        val names = host.installedAppNames().takeIf { it.isNotEmpty() } ?: return
        val notified = graph.settings[Settings.NOTIFIED_APPS]
        val known = graph.settings[Settings.KNOWN_APPS]
        if (notified == null && known == null) { graph.settings[Settings.NOTIFIED_APPS] = names.joinToString("\n") { app.yearbook.apps.AppNames.key(it) }; return }
        val seen = (notified.orEmpty().lines() + known.orEmpty().lines()).toSet()
        val fresh = names.filter { app.yearbook.apps.AppNames.key(it) !in seen }
        if (fresh.isEmpty()) return
        graph.settings[Settings.NOTIFIED_APPS] = (notified.orEmpty().lines() + fresh.map { app.yearbook.apps.AppNames.key(it) }).filter { it.isNotBlank() }.joinToString("\n")
        if (!graph.settings.flag(Settings.NOTIFY_NEW_APPS, default = true)) return
        val text = if (fresh.size == 1) "${fresh[0]} — отметить как игру или привычку? Нажмите, чтобы открыть Yearbook."
        else "${fresh.take(3).joinToString(", ")}${if (fresh.size > 3) " и ещё ${fresh.size - 3}" else ""} — отметить в Yearbook?"
        host.notify("Новая программа", text)
    }

    /** Вышла новая версия Yearbook → одно уведомление; обновление ставит окно. */
    private suspend fun checkAppUpdate() {
        graph.updates.checkIfStale() ?: return
        val release = graph.updates.takeUnnotified() ?: return
        Log.i("update", "уведомление о версии ${release.version}")
        host.notify("Вышла новая версия Yearbook ${release.version}", "Нажмите, чтобы открыть приложение и обновиться.")
    }

    suspend fun stop() {
        collectorsLock.withLock { stopCollectors() }
        processCollector.stop()
        kotlinx.coroutines.withTimeoutOrNull(2.seconds) { runCatching { graph.nowPublisher.clear() } }
        ipc?.stop()
        sync.stopServer()
        scope.cancel()
        graph.driver.close()
    }
}
