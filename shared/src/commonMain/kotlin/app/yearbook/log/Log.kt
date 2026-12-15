package app.yearbook.log

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import kotlin.concurrent.Volatile
import kotlin.time.Clock

enum class LogLevel(val letter: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

/**
 * Журнал работы приложения: строки в `<данные>/logs/<процесс>.log`, по одному файлу на процесс (окно, демон, Android).
 * Файл больше [MAX_BYTES] уходит в `<процесс>.1.log`, хранятся [KEEP] старых — журнал не растёт бесконечно.
 *
 * Пишется в фоне: вызов не ждёт диска. Падение процесса пишется сразу ([fatal]), чтобы строка успела попасть в файл.
 * Секреты в журнал не попадают: значения параметров в адресах и токены после «Bearer» заменяются на «…» ([clean]).
 * До [start] записи ждут в очереди и уходят в файл при старте.
 */
object Log {
    const val MAX_BYTES = 2L * 1024 * 1024
    const val KEEP = 3

    /** DEBUG — подробный журнал (настройка «Подробный журнал»), по умолчанию с INFO. */
    @Volatile
    var minLevel: LogLevel = LogLevel.INFO

    @Volatile
    private var file: String? = null
    private val lines = Channel<String>(capacity = 10_000, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Подробный журнал включён или выключен. */
    fun verbose(on: Boolean) {
        val level = if (on) LogLevel.DEBUG else LogLevel.INFO
        if (level != minLevel) { minLevel = level; i("app", if (on) "подробный журнал включён" else "подробный журнал выключен") }
    }

    /** Папка журналов этого процесса; null — журнал ещё не запущен. */
    val dir: String? get() = file?.let { Path(it).parent?.toString() }

    /**
     * Начать писать в `<dataDir>/logs/<process>.log`. [header] — первая строка сеанса: версия, система, режим.
     * Повторный вызов ничего не меняет.
     */
    fun start(dataDir: String, process: String, header: String) {
        if (file != null) return
        val logs = Path(dataDir, "logs")
        runCatching { SystemFileSystem.createDirectories(logs) }
        file = Path(logs, "$process.log").toString()
        i("app", "──── запуск: $header")
        scope.launch { writer() }
    }

    fun d(tag: String, message: () -> String) { if (minLevel <= LogLevel.DEBUG) add(LogLevel.DEBUG, tag, message(), null) }
    fun i(tag: String, message: String) = add(LogLevel.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = add(LogLevel.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = add(LogLevel.ERROR, tag, message, error)

    /** Процесс падает: записать сразу, мимо очереди. */
    fun fatal(tag: String, message: String, error: Throwable?) {
        val line = format(LogLevel.ERROR, tag, message, error)
        val f = file ?: return
        runCatching { SystemFileSystem.sink(Path(f), append = true).buffered().use { it.writeString(line) } }
    }

    fun add(level: LogLevel, tag: String, message: String, error: Throwable? = null) {
        if (level < minLevel) return
        // Одна и та же запись подряд (опрос недоступного демона, сбор без сети) — не чаще раза в минуту.
        val key = "$level$tag$message"
        val now = Clock.System.now().toEpochMilliseconds()
        if (key == lastKey && now - lastAt < 60_000) { repeats++; return }
        if (repeats > 0) lines.trySend(format(LogLevel.INFO, "log", "предыдущая запись повторилась ещё ${repeats} раз", null))
        lastKey = key; lastAt = now; repeats = 0
        lines.trySend(format(level, tag, message, error))
    }

    @Volatile private var lastKey: String? = null
    @Volatile private var lastAt = 0L
    @Volatile private var repeats = 0

    private fun format(level: LogLevel, tag: String, message: String, error: Throwable?): String {
        val t = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault())
        val time = "${t.date} ${t.hour.p2()}:${t.minute.p2()}:${t.second.p2()}.${(t.nanosecond / 1_000_000).toString().padStart(3, '0')}"
        val sb = StringBuilder().append(time).append(' ').append(level.letter).append(' ').append(tag).append(": ").append(clean(message))
        if (error != null) sb.append('\n').append(clean(error.stackTraceToString()).trimEnd())
        return sb.append('\n').toString()
    }

    private fun Int.p2() = toString().padStart(2, '0')

    private suspend fun writer() {
        while (true) {
            val first = lines.receive()
            val batch = StringBuilder(first)
            while (true) batch.append(lines.tryReceive().getOrNull() ?: break)
            val f = file ?: continue
            runCatching {
                rotate(f)
                SystemFileSystem.sink(Path(f), append = true).buffered().use { it.writeString(batch.toString()) }
            }
        }
    }

    private fun rotate(f: String) {
        val size = SystemFileSystem.metadataOrNull(Path(f))?.size ?: return
        if (size < MAX_BYTES) return
        val base = f.removeSuffix(".log")
        runCatching { SystemFileSystem.delete(Path("$base.$KEEP.log"), mustExist = false) }
        for (n in KEEP - 1 downTo 1) {
            val from = Path("$base.$n.log")
            if (SystemFileSystem.exists(from)) SystemFileSystem.atomicMove(from, Path("$base.${n + 1}.log"))
        }
        SystemFileSystem.atomicMove(Path(f), Path("$base.1.log"))
    }

    /** Значения параметров адреса и токены: `?code=abc&state=1` → `?code=…&state=…`, `Bearer xyz` → `Bearer …`. */
    private val query = Regex("""([?&][A-Za-z0-9_.\-]+=)[^&\s"'\]\)>]+""")
    private val bearer = Regex("""(?i)(bearer\s+)[A-Za-z0-9._~+/=\-]{8,}""")
    private val keyValue = Regex("""(?i)(token|authorization|password|secret|api[_-]?key|sign)(["']?\s*[:=]\s*["']?)[A-Za-z0-9._~+/=\-]{8,}""")

    fun clean(text: String): String = text.replace(query, "$1…").replace(bearer, "$1…").replace(keyValue, "$1$2…")

    /**
     * Последние строки всех журналов из [dir] (окно и демон на ПК), по времени. Для просмотра в настройках
     * и для отправки разработчику; [limit] — сколько строк вернуть.
     */
    fun tail(dir: String, limit: Int = 300): List<String> {
        val files = runCatching { SystemFileSystem.list(Path(dir)) }.getOrDefault(emptyList())
            .filter { it.name.endsWith(".log") && !it.name.substringBeforeLast(".log").contains('.') }
        val all = files.flatMap { p ->
            val name = p.name.removeSuffix(".log")
            val text = runCatching { SystemFileSystem.source(p).buffered().use { it.readString() } }.getOrDefault("")
            // Стек ошибки — продолжение своей строки: склеиваем, чтобы сортировка по времени его не разорвала.
            val entries = ArrayList<String>()
            for (line in text.lineSequence()) {
                if (line.isEmpty()) continue
                if (line.length > 19 && line[4] == '-' && line[10] == ' ' && line[13] == ':') entries += "[$name] $line"
                else if (entries.isNotEmpty()) entries[entries.size - 1] = entries.last() + "\n    " + line.trim()
            }
            entries.takeLast(limit)
        }
        return all.sortedBy { it.substringAfter("] ").take(23) }.takeLast(limit)
    }
}
