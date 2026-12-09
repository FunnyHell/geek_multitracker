package app.yearbook.daemon

import app.yearbook.AppGraph
import app.yearbook.DeviceProfile
import app.yearbook.Settings
import app.yearbook.SystemClock
import app.yearbook.collector.CollectorHost
import app.yearbook.collector.HostState
import app.yearbook.collector.process.ProcessCollector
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
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Фоновый сервис-коллектор. Живёт в трее, держит БД, коллекторы, синхронизацию и локальный API для UI.
 * Аргументы: `--background` — не открывать окно при старте (автозапуск с ОС).
 */
fun main(args: Array<String>) {
    val host = createNativeHost()
    val lockPath = "${host.dataDir}/daemon.lock"
    val background = "--background" in args

    // Единственный экземпляр: если демон уже работает — просто открыть окно.
    host.readFile(lockPath)?.trim()?.split(' ')?.firstOrNull()?.toLongOrNull()?.let { pid ->
        if (pid != host.currentPid() && host.isProcessAlive(pid)) {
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
    val daemon = Daemon(graph, host)
    val token = Random.nextBytes(24).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
    val port = runBlocking { daemon.start(token) }
    host.writeFile(lockPath, "${host.currentPid()} $port $token", private = true)
    if (graph.settings.flag(Settings.AUTOSTART, default = true)) host.setAutostart(true)
    if (!background) host.launchUi()

    host.runTray(daemon::trayState, daemon::onTrayAction)

    runBlocking { daemon.stop() }
    host.deleteFile(lockPath)
}

class Daemon(val graph: AppGraph, val host: NativeHost) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val sync = SyncCoordinator(graph, host::localIpv4)
    private val processCollector = ProcessCollector(host.processProbe, graph.ingest, graph.sql, graph.clock::nowMs)
    private var collectorHost: CollectorHost? = null
    private var ipc: IpcServer? = null
    private var spotifyJob: Job? = null
    var paused = false
        private set

    val status get() = collectorHost?.status?.value.orEmpty()

    suspend fun start(token: String): Int {
        startCollectors()
        sync.startServer()
        LanDiscovery(Announcement(graph.identity.deviceId, graph.deviceName, Announcement.DEFAULT_SYNC_PORT)).also { d ->
            d.start(scope)
            scope.launch { d.found.collect { (a, h) -> sync.onAnnouncement(a, h) } }
        }
        scope.launch(Dispatchers.IO) {
            delay(30.seconds)
            while (isActive) { runCatching { sync.syncAll() }; delay(15.minutes) }
        }
        val server = IpcServer(this, token)
        ipc = server
        return server.start()
    }

    /** Пересобрать коллекторы после изменения настроек или входа в сервис. */
    fun reloadCollectors() {
        scope.launch { stopCollectors(); if (!paused) startCollectors() }
    }

    private fun startCollectors() {
        val collectors = buildList {
            if (graph.settings.flag(Settings.COLLECT_PROCESSES, default = true)) add(processCollector)
            addAll(graph.cloudCollectors())
        }
        val h = CollectorHost(collectors, graph.leases, graph.clock::nowMs) {
            HostState(onBattery = false, gameRunning = processCollector.gameRunning)
        }
        h.start(scope)
        collectorHost = h
        collectors.filterIsInstance<SpotifyCollector>().firstOrNull()?.let { watchSpotifyWindow(it) }
    }

    private suspend fun stopCollectors() {
        spotifyJob?.cancel()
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
            while (isActive) {
                val snap = runCatching { host.processProbe.snapshot() }.getOrNull()
                val pids = snap?.processes?.filter { it.name.equals("Spotify.exe", true) || it.name == "spotify" }?.map { it.pid }?.toSet().orEmpty()
                val title = snap?.windows?.firstOrNull { it.pid in pids && it.title.isNotBlank() }?.title
                if (title != last) {
                    last = title
                    runCatching { collector.onWindowTitle(title) }
                }
                delay(4.seconds)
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
                scope.launch { if (paused) stopCollectors() else startCollectors(); host.updateTray() }
            }
            TrayAction.STOP_TIMERS -> scope.launch { graph.habits.stopAll(); host.updateTray() }
            TrayAction.QUIT -> host.stopTray()
        }
    }

    suspend fun stop() {
        stopCollectors()
        processCollector.stop()
        ipc?.stop()
        sync.stopServer()
        scope.cancel()
        graph.driver.close()
    }
}
