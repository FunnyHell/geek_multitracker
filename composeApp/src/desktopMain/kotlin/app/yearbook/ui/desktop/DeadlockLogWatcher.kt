package app.yearbook.ui.desktop

import app.yearbook.collector.deadlock.DeadlockLogTracker
import app.yearbook.collector.deadlock.DlLogState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Следит за game/citadel/console.log Deadlock (пишется при параметре запуска -condebug): начало матча с его номером,
 * конец матча. Файл только читается; в процесс игры ничего не внедряется.
 */
class DeadlockLogWatcher(scope: CoroutineScope) {
    private val _state = MutableStateFlow<DlLogState?>(null)
    val state: StateFlow<DlLogState?> = _state

    private val _noCondebug = MutableStateFlow(false)
    /** Игра запущена, но лог не пишется: нет параметра запуска -condebug. */
    val noCondebug: StateFlow<Boolean> = _noCondebug

    /** null — лог не найден (игра не установлена или запускается без -condebug). */
    @Volatile var logFile: File? = null
        private set

    init {
        scope.launch(Dispatchers.IO) {
            var tracker = newTracker()
            var offset = -1L
            while (isActive) {
                runCatching {
                    val f = logFile?.takeIf { it.isFile } ?: find()?.also { logFile = it; offset = -1 }
                    // С -condebug игра пишет лог с первых секунд; если через минуту после запуска файл старше процесса — параметра нет.
                    val started = gameStartMs()
                    val silent = started != null && System.currentTimeMillis() - started > 60_000 && (f == null || f.lastModified() < started)
                    _noCondebug.value = silent
                    if (silent) _state.value = null
                    else if (f != null) {
                        val len = f.length()
                        if (offset < 0 || len < offset) {
                            // Первый запуск или игра пересоздала лог: восстанавливаем состояние по хвосту файла.
                            tracker = newTracker()
                            offset = maxOf(0L, len - 512 * 1024)
                        }
                        if (len > offset) {
                            RandomAccessFile(f, "r").use { raf ->
                                raf.seek(offset)
                                val bytes = ByteArray((len - offset).toInt())
                                raf.readFully(bytes)
                                val text = String(bytes, Charsets.UTF_8).replace("\u0000", "")
                                val complete = text.lastIndexOf('\n')
                                if (complete >= 0) {
                                    text.substring(0, complete).lineSequence().forEach { tracker.feed(it) }
                                    offset += text.substring(0, complete + 1).toByteArray(Charsets.UTF_8).size
                                }
                            }
                        }
                        // Матч «висит» в логе, если игру закрыли посреди него: без игры и без записей > 10 мин — не показываем.
                        val s = tracker.state
                        val stale = s != null && !s.ended && !gameRunning() && System.currentTimeMillis() - f.lastModified() > 10 * 60_000
                        _state.value = if (stale) s.copy(ended = true) else s
                    }
                }
                delay(2_000)
            }
        }
    }

    private fun newTracker() = DeadlockLogTracker({ LocalDateTime.now().year }) { y, mo, d, h, mi, s ->
        runCatching { LocalDateTime.of(y, mo, d, h, mi, s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrDefault(0L)
    }

    private fun isGame(p: ProcessHandle) =
        p.info().command().map { it.lowercase().endsWith("\\deadlock.exe") || it.lowercase().endsWith("/deadlock") }.orElse(false)

    private fun gameRunning() = ProcessHandle.allProcesses().anyMatch(::isGame)

    /** Время запуска игры (null — не запущена). */
    private fun gameStartMs(): Long? = ProcessHandle.allProcesses().filter(::isGame).findFirst()
        .flatMap { it.info().startInstant() }.map { it.toEpochMilli() }.orElse(null)

    /** Папки библиотек Steam из libraryfolders.vdf → steamapps/common/Deadlock/game/citadel/console.log. */
    private fun find(): File? {
        val steamRoots = listOfNotNull(
            System.getenv("ProgramFiles(x86)")?.let { File(it, "Steam") }, System.getenv("ProgramFiles")?.let { File(it, "Steam") },
            File(System.getProperty("user.home"), ".steam/steam"), File(System.getProperty("user.home"), ".local/share/Steam"),
        ).filter { it.isDirectory }
        val libraries = steamRoots.flatMap { root ->
            val vdf = File(root, "steamapps/libraryfolders.vdf")
            val paths = if (vdf.isFile) Regex("\"path\"\\s+\"([^\"]+)\"").findAll(vdf.readText()).map { File(it.groupValues[1].replace("\\\\", "\\")) }.toList() else emptyList()
            listOf(root) + paths
        }.distinct()
        return libraries.map { File(it, "steamapps/common/Deadlock/game/citadel/console.log") }.firstOrNull { it.isFile }
    }
}
