package app.yearbook.collector.process

import app.yearbook.domain.GameMatchKind
import app.yearbook.domain.GamePlatform

/** Процесс ОС. name — имя исполняемого файла ("GenshinImpact.exe"; для Wine/Proton — имя .exe из cmdline). */
data class RunningProcess(val pid: Long, val name: String, val path: String?, val startedAtMs: Long? = null)

/** Видимое окно верхнего уровня. */
data class WindowInfo(val pid: Long, val title: String)

data class ProcessSnapshot(
    val processes: List<RunningProcess>,
    val windows: List<WindowInfo>,
    /** null — платформа не умеет определять активное окно (Wayland без адаптера). */
    val foregroundPid: Long?,
    /** Время без ввода пользователя; null — неизвестно. */
    val idleMs: Long?,
)

/** Платформенный источник снимков: Win32 (Toolhelp32 + EnumWindows), Linux (/proc + X11/Wayland-адаптеры). */
interface ProcessProbe {
    fun snapshot(): ProcessSnapshot

    /** Игра Steam по папке библиотеки и папке игры в `steamapps/common` ([SteamLibraryIndex]); null — манифеста нет. */
    fun steamInstall(library: String, installDir: String): SteamInstall? = null
}

data class SteamInstall(val appId: Long, val name: String, val installDir: String)

/**
 * Правило распознавания. Встроенные пресеты и пользовательские правила из game_rule приводятся к нему.
 * Если [gameId] пуст, название берётся из [titleRegex] (первая группа) или из [gameTitle].
 */
data class GameRule(
    val id: String,
    val priority: Int,
    val kind: GameMatchKind,
    val pattern: String,
    val titleRegex: String? = null,
    val gameTitle: String? = null,
    val gameId: String? = null,
    val platform: GamePlatform = GamePlatform.PC,
    val isIgnore: Boolean = false,
    val requiresWindow: Boolean = false,
) {
    internal val compiledTitle: Regex? by lazy { titleRegex?.let { Regex(it) } }
    internal val compiledPattern: Regex? by lazy {
        when (kind) {
            GameMatchKind.WINDOW_TITLE_REGEX -> Regex(pattern)
            GameMatchKind.PROCESS_PATH_GLOB -> Glob.toRegex(pattern)
            else -> null
        }
    }
}

/** Эмулятор: окно без игры распознаётся как простой, из заголовка с игрой вычищаются служебные части. */
data class EmulatorPreset(
    val id: String,
    val processNames: Set<String>,
    val platform: GamePlatform,
    val idleTitle: Regex,
    val strip: List<Regex>,
    /** Если задано — берётся первая группа (до вычистки). */
    val extract: Regex? = null,
) {
    fun gameTitle(windowTitle: String): String? {
        val t = windowTitle.trim()
        if (t.isEmpty() || idleTitle.matches(t)) return null
        var s = extract?.find(t)?.groupValues?.getOrNull(1) ?: t
        for (r in strip) s = r.replace(s, "")
        s = s.trim(' ', '-', '|', '—', '·')
        return s.takeIf { it.length >= 2 && !idleTitle.matches(it) }
    }
}

object Glob {
    /** `*` — внутри сегмента, `**` — любые сегменты; разделители путей нормализуются к '/'; без учёта регистра. */
    fun toRegex(glob: String): Regex {
        val g = glob.replace('\\', '/')
        val sb = StringBuilder("^")
        var i = 0
        while (i < g.length) {
            val c = g[i]
            when {
                c == '*' && g.getOrNull(i + 1) == '*' -> { sb.append(".*"); i++ }
                c == '*' -> sb.append("[^/]*")
                c == '?' -> sb.append("[^/]")
                c in ".()[]{}+^$|\\" -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
            i++
        }
        return Regex(sb.append('$').toString(), RegexOption.IGNORE_CASE)
    }
}
