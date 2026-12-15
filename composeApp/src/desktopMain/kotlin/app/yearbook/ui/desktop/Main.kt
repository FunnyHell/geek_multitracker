package app.yearbook.ui.desktop

import app.yearbook.log.Log
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.yearbook.collector.steam.SteamIdParser

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.yearbook.AppGraph
import app.yearbook.DeviceProfile
import app.yearbook.Settings
import app.yearbook.SystemClock
import app.yearbook.auth.CredentialVault
import app.yearbook.collector.CollectorStatus
import app.yearbook.db.CrossProcessChangeWatcher
import app.yearbook.db.DriverFactory
import app.yearbook.habits.RunningTimer
import app.yearbook.sync.DeviceRegistry
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Platform
import app.yearbook.ui.YearbookApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Desktop
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** Каталог данных, общий с демоном. `YEARBOOK_DATA_DIR` — отдельная копия (демо, проверка сборки). */
object DataDir {
    val isolated: String? = System.getenv("YEARBOOK_DATA_DIR")?.takeIf { it.isNotBlank() }

    val path: File by lazy {
        isolated?.let { return@lazy File(it).apply { mkdirs() } }
        val os = System.getProperty("os.name").lowercase()
        val base = when {
            os.contains("win") -> File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Yearbook")
            else -> File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "yearbook")
        }
        base.apply { mkdirs() }
    }
}

/**
 * Клиент локального API демона. Порт и токен демон пишет в `daemon.lock` при старте.
 * Секреты хранит только демон (DPAPI / файл 0600): UI-процесс читает и пишет их через него.
 */
class DaemonClient(private val dataDir: File) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    private fun endpoint(): Pair<Int, String>? {
        val lock = File(dataDir, "daemon.lock").takeIf { it.exists() } ?: return null
        val parts = lock.readText().trim().split(' ')
        return parts.getOrNull(1)?.toIntOrNull()?.let { it to parts.getOrElse(2) { "" } }
    }

    val available: Boolean get() = endpoint() != null && runCatching { call("GET", "/ping").first == 200 }.getOrDefault(false)

    fun call(method: String, path: String, body: ByteArray? = null, timeout: Duration = Duration.ofSeconds(10)): Pair<Int, ByteArray> {
        // Имена ключей хранилища в журнал не пишем.
        val shown = if (path.startsWith("/vault/")) "/vault/…" else path
        return try {
            send(method, path, body, timeout).also { (code, _) ->
                if (code >= 400 && !(code == 404 && path.startsWith("/vault/"))) Log.w("daemon", "$method $shown → $code")
            }
        } catch (e: Exception) {
            Log.w("daemon", "$method $shown: ${e::class.simpleName} ${e.message.orEmpty()}")
            throw e
        }
    }

    private fun send(method: String, path: String, body: ByteArray?, timeout: Duration): Pair<Int, ByteArray> {
        val (port, token) = endpoint() ?: return 503 to "Демон не запущен".toByteArray()
        val req = HttpRequest.newBuilder(URI("http://127.0.0.1:$port$path"))
            .header("X-Yearbook-Token", token)
            .timeout(timeout)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        return resp.statusCode() to resp.body()
    }

    fun text(method: String, path: String, body: String? = null, timeout: Duration = Duration.ofSeconds(10)): String {
        val (code, bytes) = call(method, path, body?.toByteArray(), timeout)
        val text = bytes.decodeToString()
        if (code !in 200..299) throw IllegalStateException(text.ifBlank { "HTTP $code" })
        return text
    }
}

class DaemonVault(private val daemon: DaemonClient) : CredentialVault {
    private fun key(k: String) = URLEncoder.encode(k, Charsets.UTF_8)
    override fun load(key: String): ByteArray? = daemon.call("GET", "/vault/${key(key)}").let { (c, b) -> if (c == 200) b else null }
    override fun save(key: String, value: ByteArray) { daemon.call("PUT", "/vault/${key(key)}", value) }
    override fun delete(key: String) { daemon.call("DELETE", "/vault/${key(key)}") }
}

class DesktopPlatform(private val daemon: DaemonClient, scope: CoroutineScope, private val updater: Updater) : Platform {
    override val isDesktop = true
    private val status = MutableStateFlow<Map<String, CollectorStatus>>(emptyMap())
    override val collectorStatus: StateFlow<Map<String, CollectorStatus>> = status
    private val deadlockLog = DeadlockLogWatcher(scope)
    override val deadlockMatch get() = deadlockLog.state
    override val deadlockLogFound: Boolean get() = deadlockLog.logFile != null
    override val deadlockNoCondebug get() = deadlockLog.noCondebug

    init {
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                status.value = runCatching { parseStatus(daemon.text("GET", "/status")) }.getOrDefault(emptyMap())
                delay(5_000)
            }
        }
    }

    private fun parseStatus(text: String) = text.lines().filter { it.isNotBlank() }.associate { line ->
        val p = line.split('\t')
        p[0] to CollectorStatus(p[0], p.getOrNull(1)?.toLongOrNull(), p.getOrNull(2)?.ifBlank { null }, p.getOrNull(3) == "1", p.getOrNull(4) == "1")
    }

    override fun openUrl(url: String) { runCatching { Desktop.getDesktop().browse(URI(url)) } }
    override fun copyToClipboard(text: String) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)

    override suspend fun login(provider: String): Result<Unit> = withContext(Dispatchers.IO) {
        // Демон открывает браузер и ждёт redirect на свой loopback; таймаут — время на ввод пароля.
        runCatching { daemon.text("POST", "/login/$provider", timeout = Duration.ofMinutes(5)); Unit }
    }

    override fun onTimersChanged(running: List<RunningTimer>) { runCatching { daemon.call("POST", "/timers") } }
    override val hasUsageAccess = true
    override fun requestUsageAccess() = Unit
    override suspend fun syncNow(): String = withContext(Dispatchers.IO) { daemon.text("POST", "/sync", timeout = Duration.ofMinutes(2)) }
    override suspend fun pairingLink(): String? = withContext(Dispatchers.IO) { runCatching { daemon.text("GET", "/pairing") }.getOrNull() }
    override suspend fun pairWith(uri: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching { daemon.text("POST", "/pair", uri, timeout = Duration.ofMinutes(2)) }
    }
    override fun userFunFactsJson(): String? = File(DataDir.path, "equivalents.json").takeIf { it.exists() }?.readText()
    override suspend fun installedApps(): List<app.yearbook.ui.InstalledApp> = withContext(Dispatchers.IO) { InstalledAppsScanner.scan() }
    override fun canInstall(release: app.yearbook.update.AppRelease) = updater.asset(release) != null
    override suspend fun installUpdate(release: app.yearbook.update.AppRelease, progress: (Float) -> Unit) =
        withContext(Dispatchers.IO) { updater.install(release, progress) }
    override fun reloadCollectors() { runCatching { daemon.call("POST", "/reload") } }
    override val hasTray = true
    override fun onThemeColors(background: Int, onBackground: Int, dark: Boolean) {
        MainWindow.colors = Triple(background, onBackground, dark)
        MainWindow.window?.let { WindowChrome.apply(it, background, onBackground, dark) }
    }
    override fun applyAutostart() { runCatching { daemon.call("POST", "/autostart") } }
    override val backupDir: String get() = File(DataDir.path, "backups").apply { mkdirs() }.absolutePath
    override fun deleteFile(path: String) { File(path).delete() }
    override fun openFolder(path: String) { runCatching { Desktop.getDesktop().open(File(path)) } }
    override suspend fun findGachaUrls() = withContext(Dispatchers.IO) { GachaUrlFinder.findAll(steamRoots()) }
    override suspend fun pickTextFile(title: String, extension: String): String? = withContext(Dispatchers.IO) {
        val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
        dialog.setFilenameFilter { _, name -> name.endsWith(".$extension", ignoreCase = true) }
        dialog.file = "*.$extension"
        dialog.isVisible = true
        val name = dialog.file ?: return@withContext null
        File(dialog.directory, name).readText()
    }

    override suspend fun pickExport(title: String): List<String> = withContext(Dispatchers.IO) {
        val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
        dialog.isMultipleMode = true
        dialog.setFilenameFilter { _, name -> name.endsWith(".json", true) || name.endsWith(".zip", true) }
        dialog.file = "*.zip;*.json"
        dialog.isVisible = true
        dialog.files.flatMap { f -> f.inputStream().use { app.yearbook.ui.ExportFiles.read(f.name, it) } }
    }

    override suspend fun detectSteamId(): String? = withContext(Dispatchers.IO) {
        steamRoots().map { File(it, "config/loginusers.vdf") }.firstOrNull { it.isFile }
            ?.let { SteamIdParser.fromLoginUsers(it.readText()) }
    }

    /** Где бывает Steam: реестр и стандартный путь на Windows; нативный, Flatpak и Snap на Linux. */
    private fun steamRoots(): List<File> {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").lowercase()
        return if (os.contains("win")) {
            val fromRegistry = runCatching {
                val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Valve\\Steam", "/v", "SteamPath").redirectErrorStream(true).start()
                p.inputStream.bufferedReader().readText().lineSequence().firstOrNull { "SteamPath" in it }
                    ?.substringAfter("REG_SZ")?.trim()
            }.getOrNull()
            listOfNotNull(fromRegistry, "C:/Program Files (x86)/Steam", "C:/Program Files/Steam").map(::File)
        } else {
            listOf("$home/.steam/steam", "$home/.local/share/Steam", "$home/.var/app/com.valvesoftware.Steam/.local/share/Steam", "$home/snap/steam/common/.local/share/Steam").map(::File)
        }
    }
}

fun main() {
    val dataDir = DataDir.path
    Log.start(
        dataDir.path, "ui",
        "окно ${app.yearbook.BuiltInKeys.appVersion ?: "dev"}, ${System.getProperty("os.name")} ${System.getProperty("os.version")}, " +
            "Java ${System.getProperty("java.version")}, pid ${ProcessHandle.current().pid()}" + (DataDir.isolated?.let { ", отдельная копия данных" } ?: ""),
    )
    Thread.setDefaultUncaughtExceptionHandler { t, e -> Log.fatal("crash", "необработанная ошибка в потоке ${t.name}", e) }
    try {
        run()
    } catch (e: Throwable) {
        // Окно не открылось: без журнала и сообщения это выглядит как «ничего не происходит».
        Log.fatal("app", "окно не запустилось", e)
        runCatching {
            javax.swing.JOptionPane.showMessageDialog(
                null, "Yearbook не запустился: ${e.message ?: e::class.simpleName}\n\nПодробности — в журнале:\n${File(dataDir, "logs")}",
                "Yearbook", javax.swing.JOptionPane.ERROR_MESSAGE,
            )
        }
        kotlin.system.exitProcess(1)
    }
}

private fun run() {
    SystemProxy.install()
    val dataDir = DataDir.path
    // PID окна: демон по нему понимает, что UI уже открыт, и не запускает второй экземпляр.
    File(dataDir, "ui.pid").apply { writeText(ProcessHandle.current().pid().toString()); deleteOnExit() }
    File(dataDir, "ui.quit").delete()
    val daemon = DaemonClient(dataDir)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    if (!daemon.available) {
        Log.i("app", "демон не отвечает, запускаю")
        DaemonLauncher.start()
        Log.i("app", if (daemon.available) "демон запущен" else "демон так и не ответил: секреты и сбор недоступны")
    } else Log.i("app", "демон уже работает")

    val driver = DriverFactory(dataDir).createDriver()
    Log.i("app", "база открыта")
    val graph = AppGraph(
        driver = driver,
        clock = SystemClock,
        vault = DaemonVault(daemon),
        profile = DeviceProfile(
            name = System.getenv("COMPUTERNAME") ?: System.getenv("HOSTNAME") ?: "ПК",
            platform = System.getProperty("os.name"),
            formFactor = "desktop",
            leasePriority = DeviceRegistry.PRIORITY_DESKTOP,
        ),
        oauthRedirect = { "http://127.0.0.1:43123/callback/$it" },
    )
    scope.launch(Dispatchers.IO) { CrossProcessChangeWatcher(graph.sql, driver).run() }
    // Проверка самого обновления идёт в отдельной копии данных со своим источником релизов.
    if (DataDir.isolated != null) System.getenv("YEARBOOK_UPDATE_URL")?.let { graph.updates.feedUrl = it }
    val updater = Updater(graph.updates) {
        // Демон закрывается и сам просит закрыться окно; без демона окно закрывает тот же файл.
        runCatching { daemon.call("POST", "/quit") }
        File(dataDir, "ui.quit").writeText("quit")
    }
    val platform = DesktopPlatform(daemon, scope, updater)
    graph.connections.onChanged = platform::reloadCollectors
    Log.verbose(graph.settings.flag(Settings.LOG_VERBOSE))
    val vm = AppViewModel(graph, platform)
    runCatching { updater.finish() }.getOrNull()?.let { vm.toast.value = it }

    application {
        val state = rememberWindowState(size = DpSize(1280.dp, 820.dp))
        fun close() { Log.i("app", "окно закрывается"); runCatching { driver.close() }; exitApplication() }
        // «Выход» в трее: демон оставляет файл ui.quit — окно закрывается вместе с ним.
        androidx.compose.runtime.LaunchedEffect(Unit) {
            val signal = File(dataDir, "ui.quit")
            while (true) {
                if (signal.exists()) { signal.delete(); close(); break }
                delay(1_000)
            }
        }
        // Свёрнутое окно ничего не пересчитывает; открытое или развёрнутое — сразу подтягивает новое с других устройств.
        androidx.compose.runtime.LaunchedEffect(state) {
            androidx.compose.runtime.snapshotFlow { !state.isMinimized }.collect { shown ->
                vm.setVisible(shown)
                if (shown) withContext(Dispatchers.IO) { runCatching { daemon.call("POST", "/sync/auto") } }
            }
        }
        Window(
            // Закрытие окна завершает UI-процесс целиком — память возвращается ОС. Демон по настройке
            // остаётся в трее (сбор данных продолжается) или выходит вместе с окном.
            onCloseRequest = {
                val toTray = (graph.settings[Settings.CLOSE_ACTION] ?: "tray") == "tray"
                if (!toTray) {
                    runCatching { daemon.call("POST", "/quit") }
                    File(dataDir, "ui.quit").delete()
                } else if (graph.settings.flag(Settings.NOTIFY_ON_TRAY, default = true)) {
                    val text = "Yearbook работает в трее\nОтслеживание продолжается. Открыть окно — двойной щелчок по значку. Поведение меняется в Настройках."
                    runCatching { daemon.call("POST", "/notify", text.toByteArray()) }
                }
                close()
            },
            state = state,
            title = DataDir.isolated?.let { "Yearbook · ${File(it).name}" } ?: "Yearbook",
            icon = appIcon,
        ) {
            window.minimumSize = java.awt.Dimension(380, 560)
            androidx.compose.runtime.LaunchedEffect(Unit) { Log.i("app", "окно открыто") }
            MainWindow.window = window
            MainWindow.colors?.let { (bg, fg, dark) -> WindowChrome.apply(window, bg, fg, dark) }
            WindowInput(vm, window) {
                YearbookApp(vm)
                val toast by vm.toast.collectAsState()
                androidx.compose.runtime.LaunchedEffect(toast) { if (toast != null && !toast!!.endsWith("…")) { delay(6_000); vm.toast.value = null } }
                toast?.let { t ->
                    androidx.compose.material3.Surface(
                        modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(24.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.inverseSurface,
                        shadowElevation = 6.dp,
                    ) { androidx.compose.material3.Text(t, modifier = androidx.compose.ui.Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) }
                }
            }
        }
    }
}

/** Окно приложения и последние цвета темы (заголовок красится после создания окна и при смене темы). */
object MainWindow {
    @Volatile var window: androidx.compose.ui.awt.ComposeWindow? = null
    @Volatile var colors: Triple<Int, Int, Boolean>? = null
}

/** Запуск демона, если UI открыли напрямую (без трея): исполняемый файл лежит рядом или указан свойством. */
object DaemonLauncher {
    fun start() {
        val explicit = System.getProperty("yearbook.daemon")?.let(::File)
        val exeName = if (System.getProperty("os.name").lowercase().contains("win")) "yearbook-daemon.exe" else "yearbook-daemon"
        val candidates = listOfNotNull(
            explicit,
            File(System.getProperty("compose.application.resources.dir") ?: ".", exeName),
            // Корень дистрибутива: <app>/runtime → <app>/yearbook-daemon(.exe).
            File(File(System.getProperty("java.home")).parentFile, exeName),
        )
        val exe = candidates.firstOrNull { it.canExecute() } ?: return Log.w("app", "демон не найден: ${candidates.joinToString { it.path }}")
        Log.i("app", "запуск ${exe.path}")
        ProcessBuilder(exe.absolutePath, "--background").inheritIO().start()
        repeat(30) { if (File(DataDir.path, "daemon.lock").exists()) return; Thread.sleep(100) }
    }
}

/** Значок окна и панели задач (рисуется tools/make_icons.py). */
private val appIcon: androidx.compose.ui.graphics.painter.Painter? by lazy {
    runCatching {
        val img = object {}.javaClass.getResourceAsStream("/yearbook.png")!!.use { javax.imageio.ImageIO.read(it) }
        androidx.compose.ui.graphics.painter.BitmapPainter(img.toComposeImageBitmap())
    }.getOrNull()
}
