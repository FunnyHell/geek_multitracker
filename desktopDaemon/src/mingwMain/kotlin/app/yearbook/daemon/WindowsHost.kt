package app.yearbook.daemon

import app.yearbook.auth.CredentialVault
import app.yearbook.collector.process.AcfParser
import app.yearbook.collector.process.ProcessProbe
import app.yearbook.collector.process.ProcessSnapshot
import app.yearbook.collector.process.RunningProcess
import app.yearbook.collector.process.SteamInstall
import app.yearbook.collector.process.WindowInfo
import platform.windows.CRYPTPROTECT_UI_FORBIDDEN
import platform.windows.CryptProtectData
import platform.windows.CryptUnprotectData
import platform.windows.DATA_BLOB
import platform.windows.NIF_ICON
import platform.windows.NIF_MESSAGE
import platform.windows.NIF_TIP
import platform.windows.NIM_ADD
import platform.windows.NIM_DELETE
import platform.windows.NIM_MODIFY
import platform.windows.NOTIFYICONDATAW
import app.yearbook.daemon.win.PROCESSENTRY32W
import app.yearbook.daemon.win.Process32FirstW
import app.yearbook.daemon.win.Process32NextW
import platform.windows.ShellExecuteW
import platform.windows.Shell_NotifyIconW
import app.yearbook.daemon.win.TH32CS_SNAPPROCESS
import app.yearbook.daemon.win.CreateToolhelp32Snapshot
import kotlinx.cinterop.CPointed
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.StableRef
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.asStableRef
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.cinterop.wcstr
import platform.windows.AppendMenuW
import platform.windows.BOOL
import platform.windows.CloseHandle
import platform.windows.CreatePopupMenu
import platform.windows.CreateWindowExW
import platform.windows.DefWindowProcW
import platform.windows.DestroyMenu
import platform.windows.DispatchMessageW
import platform.windows.DWORDVar
import platform.windows.EnumWindows
import platform.windows.GetComputerNameW
import platform.windows.GetCurrentProcessId
import platform.windows.GetCursorPos
import platform.windows.GetExitCodeProcess
import platform.windows.GetForegroundWindow
import platform.windows.GetLastInputInfo
import platform.windows.GetMessageW
import platform.windows.GetModuleFileNameW
import platform.windows.GetTickCount
import platform.windows.GetWindowTextLengthW
import platform.windows.GetWindowTextW
import platform.windows.GetWindowThreadProcessId
import platform.windows.HKEY_CURRENT_USER
import platform.windows.HWND
import platform.windows.INVALID_HANDLE_VALUE
import platform.windows.IsWindowVisible
import platform.windows.LASTINPUTINFO
import platform.windows.LPARAM
import platform.windows.LRESULT
import platform.windows.LoadIconW
import platform.windows.LocalFree
import platform.windows.MAX_PATH
import platform.windows.MF_SEPARATOR
import platform.windows.MF_STRING
import platform.windows.MSG
import platform.windows.OpenProcess
import platform.windows.POINT
import platform.windows.PROCESS_QUERY_LIMITED_INFORMATION
import platform.windows.PostMessageW
import platform.windows.PostQuitMessage
import platform.windows.QueryFullProcessImageNameW
import platform.windows.REG_SZ
import platform.windows.RegDeleteKeyValueW
import platform.windows.RegSetKeyValueW
import platform.windows.RegisterClassW
import platform.windows.SW_SHOWNORMAL
import platform.windows.SetForegroundWindow
import platform.windows.TPM_RETURNCMD
import platform.windows.TPM_RIGHTBUTTON
import platform.windows.TRUE
import platform.windows.TrackPopupMenu
import platform.windows.TranslateMessage
import platform.windows.UINT
import platform.windows.WM_APP
import platform.windows.WM_CLOSE
import platform.windows.WM_LBUTTONDBLCLK
import platform.windows.WM_RBUTTONUP
import platform.windows.WNDCLASSW
import platform.windows.WPARAM
import platform.posix.getenv

actual fun createNativeHost(): NativeHost {
    app.yearbook.net.WindowsProxy.install()
    return WindowsHost()
}

/** Win32: Toolhelp32 + EnumWindows, DPAPI, значок через Shell_NotifyIconW, автозапуск через HKCU\…\Run. */
class WindowsHost : NativeHost {

    override val dataDir: String = isolatedDataDir() ?: ((getenv("LOCALAPPDATA")?.toKString() ?: "C:\\Users\\Public") + "\\Yearbook")

    private val exePath: String = memScoped {
        val buf = allocArray<UShortVar>(MAX_PATH * 2)
        GetModuleFileNameW(null, buf, (MAX_PATH * 2).convert())
        buf.toKString()
    }
    private val exeDir = exePath.substringBeforeLast('\\')

    override val processProbe: ProcessProbe = WinProcessProbe()

    override fun vault(): CredentialVault = FileVault("$dataDir\\vault", ::dpapiProtect, ::dpapiUnprotect)

    override fun openUrl(url: String) {
        ShellExecuteW(null, "open", url, null, null, SW_SHOWNORMAL)
    }

    override fun launchUi() {
        val pid = readFile("$dataDir\\ui.pid")?.trim()?.toLongOrNull()
        // Окно уже открыто (свёрнуто или под другими окнами) — развернуть и вывести вперёд.
        if (pid != null && isProcessAlive(pid)) { focusUi(pid, exeDir.substringBeforeLast("\\app\\resources")); return }
        // Демон едет в <дистрибутив>\app\resources, лаунчер jpackage лежит в корне дистрибутива.
        listOf("$exeDir\\..\\..\\yearbook-ui.exe", "$exeDir\\yearbook-ui.exe","$exeDir\\..\\yearbook-ui\\yearbook-ui.exe")
            .firstOrNull { Files.exists(it) }
            ?.let { ShellExecuteW(null, "open", it, null, exeDir, SW_SHOWNORMAL) }
    }

    override fun setAutostart(enabled: Boolean) {
        val runKey = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        if (!enabled) { RegDeleteKeyValueW(HKEY_CURRENT_USER, runKey, "Yearbook"); return }
        val value = "\"$exePath\" --background"
        memScoped {
            val w = value.wcstr
            RegSetKeyValueW(HKEY_CURRENT_USER, runKey, "Yearbook", REG_SZ.convert(), w.ptr, ((value.length + 1) * 2).convert())
        }
    }

    override fun notify(title: String, text: String) = Tray.balloon(title, text)

    override fun installedAppNames(): List<String> {
        val roots = listOf(
            platform.windows.HKEY_LOCAL_MACHINE to "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
            platform.windows.HKEY_LOCAL_MACHINE to "SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
            HKEY_CURRENT_USER to "Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        )
        val names = LinkedHashSet<String>()
        for ((root, path) in roots) memScoped {
            val key = alloc<platform.windows.HKEYVar>()
            if (platform.windows.RegOpenKeyExW(root, path, 0u, platform.windows.KEY_READ.convert(), key.ptr) != 0) return@memScoped
            val sub = allocArray<UShortVar>(256)
            var i = 0u
            while (true) {
                val len = alloc<DWORDVar>().apply { value = 256u }
                if (platform.windows.RegEnumKeyExW(key.value, i++, sub, len.ptr, null, null, null, null) != 0) break
                val subName = sub.toKString()
                val name = regString(key.value, subName, "DisplayName") ?: continue
                if (regString(key.value, subName, "ParentKeyName") != null) continue
                if (regDword(key.value, subName, "SystemComponent") == 1u) continue
                if ((regString(key.value, subName, "InstallLocation") ?: "").contains("steamapps", ignoreCase = true)) continue
                if (name.startsWith("Microsoft Visual C++") || name.contains("Redistributable")) continue
                names += name.trim()
            }
            platform.windows.RegCloseKey(key.value)
        }
        return names.toList()
    }

    private fun regString(key: platform.windows.HKEY?, sub: String, valueName: String): String? = memScoped {
        val size = alloc<DWORDVar>().apply { value = 2048u }
        val buf = allocArray<UShortVar>(1024)
        val rc = platform.windows.RegGetValueW(key, sub, valueName, platform.windows.RRF_RT_REG_SZ.convert(), null, buf, size.ptr)
        if (rc == 0) buf.toKString().takeIf { it.isNotBlank() } else null
    }

    private fun regDword(key: platform.windows.HKEY?, sub: String, valueName: String): UInt? = memScoped {
        val size = alloc<DWORDVar>().apply { value = 4u }
        val v = alloc<DWORDVar>()
        val rc = platform.windows.RegGetValueW(key, sub, valueName, platform.windows.RRF_RT_REG_DWORD.convert(), null, v.ptr, size.ptr)
        if (rc == 0) v.value else null
    }

    override fun mediaSessions() = windowsMediaSessions()
    override fun localIpv4(): String? = detectLocalIpv4()

    override fun deviceName(): String = memScoped {
        val buf = allocArray<UShortVar>(64)
        val size = alloc<DWORDVar>().apply { value = 64u }
        if (GetComputerNameW(buf, size.ptr) != 0) buf.toKString() else "Windows PC"
    }

    override fun osName(): String = "Windows"

    override fun isProcessAlive(pid: Long): Boolean = memScoped {
        val h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION.convert(), 0, pid.convert()) ?: return@memScoped false
        val code = alloc<DWORDVar>()
        val ok = GetExitCodeProcess(h, code.ptr) != 0 && code.value == STILL_ACTIVE
        CloseHandle(h)
        ok
    }

    override fun currentPid(): Long = GetCurrentProcessId().toLong()
    override fun readFile(path: String) = Files.read(path)
    override fun writeFile(path: String, text: String, private: Boolean) = Files.write(path, text)
    override fun deleteFile(path: String) = Files.delete(path)

    // ---------- Трей ----------

    override fun runTray(state: () -> TrayState, onAction: (TrayAction) -> Unit) {
        Tray.state = state
        Tray.onAction = onAction
        memScoped {
            val cls = alloc<WNDCLASSW>()
            cls.lpfnWndProc = staticCFunction(::trayWndProc)
            cls.lpszClassName = "YearbookTray".wcstr.ptr
            RegisterClassW(cls.ptr)
            val hwnd = CreateWindowExW(0u, "YearbookTray", "Yearbook", 0u, 0, 0, 0, 0, HWND_MESSAGE, null, null, null) ?: return@memScoped
            Tray.hwnd = hwnd
            Tray.notify(NIM_ADD.convert())
            val msg = alloc<MSG>()
            while (GetMessageW(msg.ptr, null, 0u, 0u) > 0) {
                TranslateMessage(msg.ptr)
                DispatchMessageW(msg.ptr)
            }
        }
    }

    override fun updateTray() { Tray.hwnd?.let { PostMessageW(it, Tray.WM_REFRESH, 0u, 0) } }

    override fun stopTray() { Tray.hwnd?.let { PostMessageW(it, WM_CLOSE.convert(), 0u, 0) } }

    // ---------- DPAPI ----------

    private fun dpapiProtect(data: ByteArray): ByteArray = dpapi(data, protect = true) ?: error("DPAPI: шифрование не удалось")
    private fun dpapiUnprotect(data: ByteArray): ByteArray? = dpapi(data, protect = false)

    private fun dpapi(data: ByteArray, protect: Boolean): ByteArray? = memScoped {
        val input = alloc<DATA_BLOB>()
        val output = alloc<DATA_BLOB>()
        data.usePinned { pinned ->
            input.cbData = data.size.convert()
            input.pbData = pinned.addressOf(0).reinterpret<UByteVar>()
            val ok = if (protect) CryptProtectData(input.ptr, null, null, null, null, CRYPTPROTECT_UI_FORBIDDEN.convert(), output.ptr)
            else CryptUnprotectData(input.ptr, null, null, null, null, CRYPTPROTECT_UI_FORBIDDEN.convert(), output.ptr)
            if (ok == 0) return@memScoped null
        }
        val bytes = output.pbData!!.readBytes(output.cbData.toInt())
        LocalFree(output.pbData)
        bytes
    }
}

// Макросы с приведением типов cinterop не экспортирует — задаём значения явно.
private const val STILL_ACTIVE: UInt = 259u
private val HWND_MESSAGE: HWND? = (-3L).toCPointer()
private val IDI_APPLICATION = 32512L.toCPointer<UShortVar>()

/** Глобальное состояние трея: оконная процедура — C-функция без замыканий. */
private object Tray {
    var hwnd: HWND? = null
    var state: () -> TrayState = { TrayState("Yearbook", false, 0) }
    var onAction: (TrayAction) -> Unit = {}
    val WM_TRAY: UINT = (WM_APP + 1).convert()
    val WM_REFRESH: UINT = (WM_APP + 2).convert()

    /** Свой значок под размер значков трея при текущем масштабе экрана. */
    private val icon: platform.windows.HICON? by lazy { runCatching { createIcon(platform.windows.GetSystemMetrics(platform.windows.SM_CXSMICON)) }.getOrNull() }

    private fun createIcon(n: Int): platform.windows.HICON? = memScoped {
        val px = AppIcon.pixels(n)
        val bmi = alloc<platform.windows.BITMAPINFO>()
        bmi.bmiHeader.biSize = sizeOf<platform.windows.BITMAPINFOHEADER>().convert()
        bmi.bmiHeader.biWidth = n
        bmi.bmiHeader.biHeight = -n // строки сверху вниз
        bmi.bmiHeader.biPlanes = 1u
        bmi.bmiHeader.biBitCount = 32u
        bmi.bmiHeader.biCompression = platform.windows.BI_RGB.convert()
        val bits = alloc<kotlinx.cinterop.COpaquePointerVar>()
        val color = platform.windows.CreateDIBSection(null, bmi.ptr, platform.windows.DIB_RGB_COLORS.convert(), bits.ptr, null, 0u) ?: return@memScoped null
        val dst = bits.value!!.reinterpret<kotlinx.cinterop.IntVar>()
        for (i in px.indices) dst[i] = px[i] // BGRA в памяти = ARGB в Int (little-endian)
        val mask = platform.windows.CreateBitmap(n, n, 1u, 1u, null)
        val info = alloc<platform.windows.ICONINFO>()
        info.fIcon = TRUE
        info.hbmColor = color
        info.hbmMask = mask
        val h = platform.windows.CreateIconIndirect(info.ptr)
        platform.windows.DeleteObject(color)
        platform.windows.DeleteObject(mask)
        h
    }

    /** Всплывающее уведомление (NIF_INFO): в Windows 10/11 становится toast-уведомлением от значка. */
    fun balloon(title: String, text: String) = memScoped {
        if (hwnd == null) return@memScoped
        val nid = alloc<NOTIFYICONDATAW>()
        nid.cbSize = sizeOf<NOTIFYICONDATAW>().convert()
        nid.hWnd = hwnd
        nid.uID = 1u
        nid.uFlags = platform.windows.NIF_INFO.convert()
        val t = title.take(63)
        for (i in t.indices) nid.szInfoTitle[i] = t[i].code.toUShort()
        nid.szInfoTitle[t.length] = 0u
        val b = text.take(255)
        for (i in b.indices) nid.szInfo[i] = b[i].code.toUShort()
        nid.szInfo[b.length] = 0u
        nid.dwInfoFlags = platform.windows.NIIF_INFO.convert()
        Shell_NotifyIconW(NIM_MODIFY.convert(), nid.ptr)
    }

    fun notify(op: UInt) = memScoped {
        val nid = alloc<NOTIFYICONDATAW>()
        nid.cbSize = sizeOf<NOTIFYICONDATAW>().convert()
        nid.hWnd = hwnd
        nid.uID = 1u
        nid.uFlags = (NIF_ICON or NIF_MESSAGE or NIF_TIP).convert()
        nid.uCallbackMessage = WM_TRAY
        nid.hIcon = icon ?: LoadIconW(null, IDI_APPLICATION)
        val tip = state().tooltip.take(120)
        for (i in tip.indices) nid.szTip[i] = tip[i].code.toUShort()
        nid.szTip[tip.length] = 0u
        Shell_NotifyIconW(op, nid.ptr)
    }

    fun showMenu() = memScoped {
        val s = state()
        val menu = CreatePopupMenu() ?: return@memScoped
        AppendMenuW(menu, MF_STRING.convert(), 1uL, "Открыть Yearbook")
        AppendMenuW(menu, MF_STRING.convert(), 2uL, "Синхронизировать сейчас")
        AppendMenuW(menu, MF_STRING.convert(), 3uL, if (s.paused) "Возобновить отслеживание" else "Приостановить отслеживание")
        if (s.runningTimers > 0) AppendMenuW(menu, MF_STRING.convert(), 4uL, "Остановить таймеры (${s.runningTimers})")
        AppendMenuW(menu, MF_SEPARATOR.convert(), 0uL, null)
        AppendMenuW(menu, MF_STRING.convert(), 5uL, "Выход")
        val pt = alloc<POINT>()
        GetCursorPos(pt.ptr)
        SetForegroundWindow(hwnd)
        val cmd = TrackPopupMenu(menu, (TPM_RETURNCMD or TPM_RIGHTBUTTON).convert(), pt.x, pt.y, 0, hwnd, null)
        DestroyMenu(menu)
        when (cmd) {
            1 -> onAction(TrayAction.OPEN)
            2 -> onAction(TrayAction.SYNC)
            3 -> onAction(TrayAction.PAUSE_TOGGLE)
            4 -> onAction(TrayAction.STOP_TIMERS)
            5 -> onAction(TrayAction.QUIT)
        }
    }
}

/** WM_USER + 5: щелчок по уведомлению значка. */
private const val NIN_BALLOONUSERCLICK = 0x405

private fun trayWndProc(hwnd: HWND?, msg: UINT, wParam: WPARAM, lParam: LPARAM): LRESULT {
    when (msg) {
        Tray.WM_TRAY -> when (lParam.toInt()) {
            WM_LBUTTONDBLCLK, NIN_BALLOONUSERCLICK -> Tray.onAction(TrayAction.OPEN)
            WM_RBUTTONUP -> Tray.showMenu()
        }
        Tray.WM_REFRESH -> Tray.notify(NIM_MODIFY.convert())
        WM_CLOSE.convert<UINT>() -> {
            Tray.notify(NIM_DELETE.convert())
            PostQuitMessage(0)
            return 0
        }
    }
    return DefWindowProcW(hwnd, msg, wParam, lParam)
}

/** Снимок процессов и окон Win32. Путь к exe кэшируется по PID: OpenProcess на каждый процесс раз в 10 с не нужен. */
class WinProcessProbe : ProcessProbe {
    private val pathCache = HashMap<Long, String?>()
    private var library: Map<String, SteamInstall>? = null
    private var libraryAt = 0u

    override fun snapshot(): ProcessSnapshot {
        val processes = ArrayList<RunningProcess>()
        val snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS.convert(), 0u)
        if (snap != null && snap != INVALID_HANDLE_VALUE) memScoped {
            val pe = alloc<PROCESSENTRY32W>()
            pe.dwSize = sizeOf<PROCESSENTRY32W>().convert()
            if (Process32FirstW(snap, pe.ptr) != 0) {
                do {
                    val pid = pe.th32ProcessID.toLong()
                    if (pid != 0L) processes += RunningProcess(pid, pe.szExeFile.toKString(), pathCache.getOrPut(pid) { imagePath(pid) })
                } while (Process32NextW(snap, pe.ptr) != 0)
            }
            CloseHandle(snap)
        }
        val alive = processes.mapTo(HashSet()) { it.pid }
        pathCache.keys.retainAll(alive)

        val windows = ArrayList<WindowInfo>()
        val ref = StableRef.create(windows)
        EnumWindows(staticCFunction(::enumWindow), ref.asCPointer().rawValue.toLong())
        ref.dispose()

        val fg = GetForegroundWindow()?.let { h -> memScoped { val p = alloc<DWORDVar>(); GetWindowThreadProcessId(h, p.ptr); p.value.toLong() } }
        val idle = memScoped {
            val lii = alloc<LASTINPUTINFO>()
            lii.cbSize = sizeOf<LASTINPUTINFO>().convert()
            if (GetLastInputInfo(lii.ptr) != 0) (GetTickCount() - lii.dwTime).toLong() else null
        }
        return ProcessSnapshot(processes, windows, fg, idle)
    }

    private fun imagePath(pid: Long): String? = memScoped {
        val h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION.convert(), 0, pid.convert()) ?: return@memScoped null
        val buf = allocArray<UShortVar>(1024)
        val size = alloc<DWORDVar>().apply { value = 1024u }
        val ok = QueryFullProcessImageNameW(h, 0u, buf, size.ptr) != 0
        CloseHandle(h)
        if (ok) buf.toKString() else null
    }

    /** Библиотеки Steam: steamapps/libraryfolders.vdf → appmanifest_*.acf. Перечитываются раз в 10 минут. */
    override fun steamLibrary(): Map<String, SteamInstall> {
        val now = GetTickCount()
        library?.takeIf { now - libraryAt < 600_000u }?.let { return it }
        val roots = listOf("C:\\Program Files (x86)\\Steam", "C:\\Program Files\\Steam")
        val folders = roots.flatMap { r ->
            listOf(r) + (Files.read("$r\\steamapps\\libraryfolders.vdf")?.let(AcfParser::libraryFolders).orEmpty())
        }.distinct()
        val map = HashMap<String, SteamInstall>()
        for (f in folders) for (name in Files.list("$f\\steamapps")) {
            if (!name.startsWith("appmanifest_")) continue
            Files.read("$f\\steamapps\\$name")?.let(AcfParser::parse)?.let { map[it.installDir.lowercase()] = it }
        }
        library = map
        libraryAt = now
        return map
    }
}

/** Окна верхнего уровня с PID (включая свёрнутые). */
private fun enumAllWindows(hwnd: HWND?, lParam: LPARAM): BOOL {
    if (hwnd == null || IsWindowVisible(hwnd) == 0 || GetWindowTextLengthW(hwnd) <= 0) return TRUE
    val list = lParam.toCPointer<CPointed>()!!.asStableRef<ArrayList<Pair<HWND, Long>>>().get()
    memScoped {
        val pid = alloc<DWORDVar>()
        GetWindowThreadProcessId(hwnd, pid.ptr)
        list += hwnd to pid.value.toLong()
    }
    return TRUE
}

/**
 * Вывести окно UI вперёд. PID из ui.pid — процесс JVM; окно может принадлежать ему или лаунчеру jpackage,
 * поэтому подходит любое окно процесса `yearbook-ui.exe` из того же дистрибутива, что и демон.
 */
private fun focusUi(uiPid: Long, distRoot: String) {
    val windows = ArrayList<Pair<HWND, Long>>()
    val ref = StableRef.create(windows)
    EnumWindows(staticCFunction(::enumAllWindows), ref.asCPointer().rawValue.toLong())
    ref.dispose()
    fun image(pid: Long): String? = memScoped {
        val h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION.convert(), 0, pid.convert()) ?: return@memScoped null
        val buf = allocArray<UShortVar>(1024)
        val size = alloc<DWORDVar>().apply { value = 1024u }
        val ok = QueryFullProcessImageNameW(h, 0u, buf, size.ptr) != 0
        CloseHandle(h)
        if (ok) buf.toKString() else null
    }
    val target = windows.firstOrNull { it.second == uiPid }
        ?: windows.firstOrNull { (_, pid) -> image(pid)?.let { it.startsWith(distRoot, ignoreCase = true) && it.endsWith("\\yearbook-ui.exe", ignoreCase = true) } == true }
        ?: return
    if (platform.windows.IsIconic(target.first) != 0) platform.windows.ShowWindow(target.first, platform.windows.SW_RESTORE)
    SetForegroundWindow(target.first)
}

private fun enumWindow(hwnd: HWND?, lParam: LPARAM): BOOL {
    if (hwnd == null || IsWindowVisible(hwnd) == 0) return TRUE
    val len = GetWindowTextLengthW(hwnd)
    if (len <= 0) return TRUE
    val list = lParam.toCPointer<CPointed>()!!.asStableRef<ArrayList<WindowInfo>>().get()
    memScoped {
        val buf = allocArray<UShortVar>(len + 1)
        GetWindowTextW(hwnd, buf, len + 1)
        val pid = alloc<DWORDVar>()
        GetWindowThreadProcessId(hwnd, pid.ptr)
        list += WindowInfo(pid.value.toLong(), buf.toKString())
    }
    return TRUE
}
