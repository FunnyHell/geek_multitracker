package app.yearbook.collector.process

import app.yearbook.domain.GameMatchKind
import app.yearbook.domain.GamePlatform
import app.yearbook.ingest.GameKey

/** Результат распознавания одного процесса. */
sealed interface Recognition {
    data class Game(val key: GameKey, val gameId: String?, val label: String, val pids: Set<Long>) : Recognition {
        /** Ключ слияния нескольких процессов одной игры в одну сессию. */
        val stableKey: String get() = gameId ?: key.steamAppId?.let { "steam:$it" } ?: "${key.platform}:${key.title.lowercase()}"
    }
    data object Ignored : Recognition
}

/**
 * Сопоставление процессов с играми. Порядок:
 * 1) правила по убыванию priority (пользовательские > 0 > пресеты), включая правила-исключения;
 * 2) эмуляторы — название игры из заголовка окна;
 * 3) Steam: путь внутри steamapps/common/<dir> и манифест appmanifest_*.acf.
 * Неизвестные процессы не учитываются: трекер не следит за всем подряд.
 */
class GameRecognizer(
    userRules: List<GameRule>,
    private val steamInstall: (library: String, installDir: String) -> SteamInstall? = { _, _ -> null },
    presets: List<GameRule> = Presets.games,
    private val emulators: List<EmulatorPreset> = Presets.emulators,
) {
    private val rules = (userRules + presets).sortedByDescending { it.priority }

    fun recognize(snapshot: ProcessSnapshot): List<Recognition.Game> {
        val titlesByPid = snapshot.windows.groupBy({ it.pid }, { it.title })
        val found = LinkedHashMap<String, Recognition.Game>()
        for (p in snapshot.processes) {
            val r = recognize(p, titlesByPid[p.pid].orEmpty()) as? Recognition.Game ?: continue
            val prev = found[r.stableKey]
            found[r.stableKey] = if (prev == null) r else prev.copy(pids = prev.pids + r.pids)
        }
        return found.values.toList()
    }

    fun recognize(p: RunningProcess, windowTitles: List<String>): Recognition? {
        val name = p.name.lowercase()
        val path = p.path?.replace('\\', '/')
        for (rule in rules) {
            if (rule.requiresWindow && windowTitles.isEmpty()) continue
            val title = when (rule.kind) {
                GameMatchKind.PROCESS_NAME -> if (name == rule.pattern.lowercase()) titleFor(rule, windowTitles) ?: "" else null
                GameMatchKind.PROCESS_PATH_GLOB -> if (path != null && rule.compiledPattern!!.matches(path)) titleFor(rule, windowTitles) ?: "" else null
                GameMatchKind.WINDOW_TITLE_REGEX -> windowTitles.firstNotNullOfOrNull { t ->
                    rule.compiledPattern!!.find(t)?.let { m ->
                        rule.gameTitle ?: m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() } ?: t
                    }
                }
                GameMatchKind.ANDROID_PACKAGE -> null
            } ?: continue
            if (rule.isIgnore) return Recognition.Ignored
            val finalTitle = title.ifBlank { rule.gameTitle ?: p.name.substringBeforeLast('.') }
            return Recognition.Game(GameKey(finalTitle, rule.platform), rule.gameId, finalTitle, setOf(p.pid))
        }
        if (name in Presets.ignored) return Recognition.Ignored

        emulators.firstOrNull { name in it.processNames }?.let { emu ->
            val title = windowTitles.firstNotNullOfOrNull { emu.gameTitle(it) } ?: return Recognition.Ignored
            return Recognition.Game(GameKey(title, emu.platform), null, title, setOf(p.pid))
        }

        if (path != null && windowTitles.isNotEmpty()) {
            val m = Regex("(?i)^(.*)/steamapps/common/([^/]+)/").find(path)
            if (m != null) {
                val (library, dir) = m.destructured
                val install = steamInstall(library, dir)
                val title = install?.name ?: dir
                // По имени папки — только если манифеста нет совсем; aliasTitle сведёт такую игру с настоящей, когда та найдётся.
                return Recognition.Game(
                    GameKey(title, GamePlatform.PC, steamAppId = install?.appId, aliasTitle = dir.takeIf { install != null && !it.equals(title, true) }),
                    null, title, setOf(p.pid),
                )
            }
        }
        return null
    }

    private fun titleFor(rule: GameRule, windowTitles: List<String>): String? {
        val regex = rule.compiledTitle ?: return rule.gameTitle
        return windowTitles.firstNotNullOfOrNull { regex.find(it)?.groupValues?.getOrNull(1)?.trim()?.takeIf { s -> s.isNotEmpty() } }
            ?: rule.gameTitle
    }
}

/** Разбор appmanifest_*.acf (Valve KeyValues): нужны appid, name, installdir. */
object AcfParser {
    fun parse(text: String): SteamInstall? {
        val values = HashMap<String, String>()
        val token = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"")
        for (line in text.lineSequence()) {
            val t = token.findAll(line).map { it.groupValues[1] }.toList()
            if (t.size == 2) values.getOrPut(t[0].lowercase()) { t[1].replace("\\\\", "\\") }
        }
        return SteamInstall(
            appId = values["appid"]?.toLongOrNull() ?: return null,
            name = values["name"] ?: return null,
            installDir = values["installdir"] ?: return null,
        )
    }

    /** Пути библиотек из steamapps/libraryfolders.vdf. */
    fun libraryFolders(vdf: String): List<String> =
        Regex("\"path\"\\s+\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(vdf).map { it.groupValues[1].replace("\\\\", "\\") }.toList()
}
