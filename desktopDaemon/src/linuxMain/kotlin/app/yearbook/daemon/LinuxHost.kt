package app.yearbook.daemon

import app.yearbook.auth.CredentialVault
import app.yearbook.collector.process.AcfParser
import app.yearbook.collector.process.ProcessProbe
import app.yearbook.collector.process.ProcessSnapshot
import app.yearbook.collector.process.RunningProcess
import app.yearbook.collector.process.SteamInstall
import app.yearbook.collector.process.WindowInfo
import app.yearbook.core.MiniJson
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.set
import kotlinx.cinterop.toKString
import platform.posix.chmod
import platform.posix.getenv
import platform.posix.gethostname
import platform.posix.getpid
import platform.posix.kill
import platform.posix.readlink
import platform.posix.system
import platform.posix.time

actual fun createNativeHost(): NativeHost = LinuxHost()

private fun env(name: String): String? = getenv(name)?.toKString()?.takeIf { it.isNotEmpty() }

private fun readLink(path: String): String? = memScoped {
    val buf = allocArray<ByteVar>(4096)
    val n = readlink(path, buf, 4095.convert()).toInt()
    if (n <= 0) null else { buf[n] = 0; buf.toKString() }
}

/** Экранирование для sh: аргумент в одинарных кавычках. */
private fun shQuote(s: String) = "'" + s.replace("'", "'\\''") + "'"

class LinuxHost : NativeHost {
    private val home = env("HOME") ?: "/tmp"
    override val dataDir: String = isolatedDataDir() ?: ((env("XDG_DATA_HOME") ?: "$home/.local/share") + "/yearbook")
    private val exePath = readLink("/proc/self/exe") ?: "yearbook-daemon"
    private val exeDir = exePath.substringBeforeLast('/')

    override val processProbe: ProcessProbe = LinuxProcessProbe(home)

    override fun vault(): CredentialVault =
        FileVault("$dataDir/vault", { it }, { it }, afterWrite = { chmod(it, "600".toUInt(8).convert()) })

    override fun openUrl(url: String) { system("xdg-open ${shQuote(url)} >/dev/null 2>&1 &") }

    override fun launchUi() {
        val pid = readFile("$dataDir/ui.pid")?.trim()?.toLongOrNull()
        if (pid != null && isProcessAlive(pid)) return
        // jpackage на Linux: <корень>/bin/yearbook-ui, демон — в <корень>/lib/app/resources.
        listOf("$exeDir/../../../bin/yearbook-ui", "$exeDir/yearbook-ui","$exeDir/../yearbook-ui/bin/yearbook-ui", "/opt/yearbook-ui/bin/yearbook-ui")
            .firstOrNull { Files.exists(it) }
            ?.let { system("${shQuote(it)} >/dev/null 2>&1 &") }
    }

    override fun setAutostart(enabled: Boolean) {
        val file = (env("XDG_CONFIG_HOME") ?: "$home/.config") + "/autostart/yearbook.desktop"
        if (!enabled) { Files.delete(file); return }
        Files.write(
            file,
            """
            [Desktop Entry]
            Type=Application
            Name=Yearbook
            Comment=Трекер активности — фоновый сервис
            Exec="$exePath" --background
            Icon=office-calendar
            X-GNOME-Autostart-enabled=true
            NoDisplay=true
            """.trimIndent() + "\n",
        )
    }

    override fun notify(title: String, text: String) {
        system("notify-send -a Yearbook ${shQuote(title)} ${shQuote(text)} >/dev/null 2>&1 &")
    }

    override fun mediaSessions() = linuxMediaSessions()
    override fun localIpv4(): String? = detectLocalIpv4()

    override fun deviceName(): String = memScoped {
        val buf = allocArray<ByteVar>(256)
        if (gethostname(buf, 255.convert()) == 0) buf.toKString() else "Linux"
    }

    override fun osName(): String = "Linux"
    override fun isProcessAlive(pid: Long): Boolean = kill(pid.toInt(), 0) == 0
    override fun currentPid(): Long = getpid().toLong()
    override fun readFile(path: String) = Files.read(path)
    override fun writeFile(path: String, text: String, private: Boolean) {
        Files.write(path, text)
        if (private) chmod(path, "600".toUInt(8).convert())
    }
    override fun deleteFile(path: String) = Files.delete(path)

    override fun runTray(state: () -> TrayState, onAction: (TrayAction) -> Unit) = SniTray.run(state, onAction)
    override fun updateTray() = SniTray.refresh()
    override fun stopTray() = SniTray.stop()
}

/**
 * Активное окно на Linux. На Wayland единого API нет, поэтому — адаптеры по композиторам через их
 * штатные утилиты (один вызов раз в 10–15 с). Без подходящего адаптера коллектор работает в режиме
 * «только процесс»: время запуска учитывается, фокус — нет.
 */
interface WindowAdapter {
    val name: String
    fun windows(): List<WindowInfo>
    fun activePid(): Long?
}

private class HyprlandAdapter : WindowAdapter {
    override val name = "hyprland"
    private var cache: List<Pair<WindowInfo, Boolean>> = emptyList()
    override fun windows(): List<WindowInfo> {
        val json = runCommand("hyprctl clients -j") ?: return emptyList()
        cache = MiniJson.arr(MiniJson.parse(json)).map { MiniJson.obj(it) }.map { o ->
            WindowInfo((o["pid"] as Double).toLong(), o["title"] as? String ?: "") to ((o["focusHistoryID"] as? Double) == 0.0)
        }
        return cache.map { it.first }
    }
    override fun activePid(): Long? = cache.firstOrNull { it.second }?.first?.pid
}

private class SwayAdapter : WindowAdapter {
    override val name = "sway"
    private var focused: Long? = null
    override fun windows(): List<WindowInfo> {
        val tree = runCommand("swaymsg -t get_tree -r")?.let(MiniJson::parse) ?: return emptyList()
        val out = ArrayList<WindowInfo>()
        focused = null
        fun walk(n: Any?) {
            val o = MiniJson.obj(n)
            val pid = (o["pid"] as? Double)?.toLong()
            if (pid != null) {
                out += WindowInfo(pid, o["name"] as? String ?: "")
                if (o["focused"] == true) focused = pid
            }
            (o["nodes"] as? List<*>)?.forEach(::walk)
            (o["floating_nodes"] as? List<*>)?.forEach(::walk)
        }
        walk(tree)
        return out
    }
    override fun activePid(): Long? = focused
}

private class X11Adapter : WindowAdapter {
    override val name = "x11"
    private val ids = HashMap<Long, Long>()
    override fun windows(): List<WindowInfo> {
        // wmctrl -lp: "0x04200007  0 12345 host Заголовок окна"
        ids.clear()
        return runCommand("wmctrl -lp")?.lineSequence()?.mapNotNull { line ->
            val p = line.trim().split(Regex("\\s+"), limit = 5)
            if (p.size < 4) return@mapNotNull null
            val id = p[0].removePrefix("0x").toLongOrNull(16) ?: return@mapNotNull null
            val pid = p[2].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            ids[id] = pid
            WindowInfo(pid, p.getOrElse(4) { "" })
        }?.toList().orEmpty()
    }
    override fun activePid(): Long? {
        val out = runCommand("xprop -root _NET_ACTIVE_WINDOW") ?: return null
        val id = Regex("0x([0-9a-fA-F]+)").find(out)?.groupValues?.get(1)?.toLongOrNull(16) ?: return null
        return ids[id] ?: runCommand("xprop -id 0x${id.toString(16)} _NET_WM_PID")?.substringAfter('=')?.trim()?.toLongOrNull()
    }
}

/** GNOME (Wayland): нужно расширение «Window Calls» — оно отдаёт список окон по D-Bus. */
private class GnomeAdapter : WindowAdapter {
    override val name = "gnome"
    private var focused: Long? = null
    override fun windows(): List<WindowInfo> {
        val raw = runCommand(
            "gdbus call --session --dest org.gnome.Shell --object-path /org/gnome/Shell/Extensions/Windows " +
                "--method org.gnome.Shell.Extensions.Windows.List",
        ) ?: return emptyList()
        val json = raw.substringAfter('\'').substringBeforeLast('\'')
        focused = null
        return runCatching { MiniJson.arr(MiniJson.parse(json)) }.getOrDefault(emptyList()).mapNotNull { w ->
            val o = MiniJson.obj(w)
            val pid = (o["pid"] as? Double)?.toLong() ?: return@mapNotNull null
            if (o["focus"] == true) focused = pid
            WindowInfo(pid, (o["title"] as? String) ?: (o["wm_class"] as? String) ?: "")
        }
    }
    override fun activePid(): Long? = focused
}

/** KDE Plasma (Wayland): kdotool даёт активное окно (список окон для заголовков — только активного). */
private class KdeAdapter : WindowAdapter {
    override val name = "kde"
    private var active: WindowInfo? = null
    override fun windows(): List<WindowInfo> {
        val out = runCommand("kdotool getactivewindow getwindowpid getwindowname")?.lines()?.filter { it.isNotBlank() }
        active = out?.takeIf { it.size >= 2 }?.let { WindowInfo(it[0].trim().toLongOrNull() ?: return@let null, it[1]) }
        return listOfNotNull(active)
    }
    override fun activePid(): Long? = active?.pid
}

private object NoWindows : WindowAdapter {
    override val name = "none"
    override fun windows() = emptyList<WindowInfo>()
    override fun activePid(): Long? = null
}

private fun detectAdapter(): WindowAdapter {
    val desktop = env("XDG_CURRENT_DESKTOP").orEmpty().uppercase()
    val wayland = env("WAYLAND_DISPLAY") != null || env("XDG_SESSION_TYPE") == "wayland"
    fun has(tool: String) = runCommand("command -v $tool") != null
    return when {
        env("HYPRLAND_INSTANCE_SIGNATURE") != null && has("hyprctl") -> HyprlandAdapter()
        env("SWAYSOCK") != null && has("swaymsg") -> SwayAdapter()
        !wayland && env("DISPLAY") != null && has("wmctrl") && has("xprop") -> X11Adapter()
        "GNOME" in desktop && has("gdbus") -> GnomeAdapter()
        "KDE" in desktop && has("kdotool") -> KdeAdapter()
        env("DISPLAY") != null && has("wmctrl") && has("xprop") -> X11Adapter() // XWayland-окна
        else -> NoWindows
    }
}

class LinuxProcessProbe(private val home: String) : ProcessProbe {
    private val adapter: WindowAdapter by lazy { detectAdapter() }
    private var library: Map<String, SteamInstall>? = null
    private var libraryAt = 0L

    override fun snapshot(): ProcessSnapshot {
        val processes = Files.list("/proc").mapNotNull { it.toLongOrNull() }.mapNotNull { pid -> process(pid) }
        val windows = runCatching { adapter.windows() }.getOrDefault(emptyList())
        return ProcessSnapshot(processes, windows, runCatching { adapter.activePid() }.getOrNull(), idleMs())
    }

    /**
     * Нативный процесс — имя из /proc/<pid>/exe. Wine/Proton — имя .exe из первого аргумента командной строки
     * (сам процесс — wine64-preloader), путь — Windows-путь игры, внутри которого виден steamapps/common.
     */
    private fun process(pid: Long): RunningProcess? {
        val cmdline = Files.readBytes("/proc/$pid/cmdline")?.decodeToString()?.split('\u0000')?.filter { it.isNotEmpty() }.orEmpty()
        val first = cmdline.firstOrNull()
        if (first != null && first.endsWith(".exe", ignoreCase = true)) {
            return RunningProcess(pid, first.substringAfterLast('\\').substringAfterLast('/'), first.replace('\\', '/'))
        }
        val exe = readLink("/proc/$pid/exe")
        val name = exe?.substringAfterLast('/') ?: Files.read("/proc/$pid/comm")?.trim() ?: return null
        return RunningProcess(pid, name, exe)
    }

    private fun idleMs(): Long? = when {
        env("WAYLAND_DISPLAY") == null && env("DISPLAY") != null -> runCommand("xprintidle")?.trim()?.toLongOrNull()
        "GNOME" in env("XDG_CURRENT_DESKTOP").orEmpty().uppercase() -> runCommand(
            "gdbus call --session --dest org.gnome.Mutter.IdleMonitor --object-path /org/gnome/Mutter/IdleMonitor/Core " +
                "--method org.gnome.Mutter.IdleMonitor.GetIdletime",
        )?.let { Regex("(\\d+)").find(it)?.value?.toLongOrNull() }
        else -> null
    }

    override fun steamLibrary(): Map<String, SteamInstall> {
        val now = time(null)
        library?.takeIf { now - libraryAt < 600 }?.let { return it }
        val roots = listOf("$home/.steam/steam", "$home/.local/share/Steam", "$home/.var/app/com.valvesoftware.Steam/.local/share/Steam")
        val folders = roots.flatMap { r -> listOf(r) + (Files.read("$r/steamapps/libraryfolders.vdf")?.let(AcfParser::libraryFolders).orEmpty()) }.distinct()
        val map = HashMap<String, SteamInstall>()
        for (f in folders) for (name in Files.list("$f/steamapps")) {
            if (name.startsWith("appmanifest_")) Files.read("$f/steamapps/$name")?.let(AcfParser::parse)?.let { map[it.installDir.lowercase()] = it }
        }
        library = map
        libraryAt = now
        return map
    }
}
