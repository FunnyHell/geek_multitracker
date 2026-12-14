package app.yearbook.ui.desktop

import app.yearbook.collector.process.Presets
import app.yearbook.ui.AppHints
import app.yearbook.ui.InstalledApp
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Установленные программы на ПК. Windows — ключи Uninstall реестра (DisplayName + exe из DisplayIcon
 * или из папки установки); Linux — .desktop-файлы. Идентификатор — "exe:<имя.exe>", его же видит сборщик процессов.
 */
object InstalledAppsScanner {
    private val gameDirs = listOf("steamapps", "\\games\\", "/games/", "epic games", "gog galaxy", "hoyoplay", "riot games", "ubisoft", "ea games", "battle.net", "wuthering waves", "genshin")
    private val skipNames = listOf("uninstall", "unins0", "update", "setup", "crash", "helper", "redist", "vc_redist", "launcher_updater")

    fun scan(): List<InstalledApp> = runCatching {
        if (System.getProperty("os.name").startsWith("Windows")) windows() else linux()
    }.getOrDefault(emptyList())
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }

    /** Метка строк о запущенных программах в ответе PowerShell. */
    private const val RUN = "@run"

    /** PowerShell, а не reg.exe: reg выводит в OEM-кодировке и портит кириллицу. */
    private const val PS = "[Console]::OutputEncoding=[Text.Encoding]::UTF8; " +
        "Get-ItemProperty 'HKLM:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*'," +
        "'HKLM:\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*'," +
        "'HKCU:\\Software\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*' -ErrorAction SilentlyContinue | " +
        "Where-Object { \$_.DisplayName -and -not \$_.SystemComponent -and -not \$_.ParentKeyName } | " +
        "ForEach-Object { \$_.DisplayName + [char]9 + \$_.InstallLocation + [char]9 + \$_.DisplayIcon }; " +
        // Запущенные программы с окном. У игр с античитом путь и описание скрыты, а имя и заголовок видны.
        "Get-Process | Where-Object { \$_.MainWindowTitle } | " +
        "ForEach-Object { '$RUN' + [char]9 + \$_.ProcessName + [char]9 + \$_.MainWindowTitle + [char]9 + \$_.Path + [char]9 + \$_.Description }"

    private fun windows(): List<InstalledApp> {
        val text = run("powershell", "-NoProfile", "-NonInteractive", "-Command", PS) ?: return emptyList()
        val (processes, installed) = text.lineSequence().partition { it.startsWith("$RUN\t") }
        // Установленные идут первыми: distinctBy оставит их, а запущенные добавятся, только если иначе их не видно.
        return installed(installed) + running(processes)
    }

    /** Служебные окна Windows и мы сами. */
    private val shell = setOf("applicationframehost", "textinputhost", "systemsettings", "explorer", "yearbook-ui", "shellexperiencehost", "searchhost")

    internal fun running(lines: List<String>): List<InstalledApp> = lines.mapNotNull { line ->
        val (process, title, path, about) = (line.split('\t').drop(1) + List(4) { "" }).take(4).map { it.trim() }
        val exe = process.lowercase() + ".exe"
        if (process.isBlank() || process.lowercase() in shell || exe == Presets.GENERIC_LAUNCHER) return@mapNotNull null
        if ("\\windows\\" in path.lowercase() || "steamapps" in path.lowercase()) return@mapNotNull null
        val unreal = exe.endsWith("-win64-shipping.exe")
        InstalledApp(
            packageName = "exe:$exe",
            // Заголовок окна игры — её название, а у обычных программ там открытый документ.
            label = about.ifBlank { if (unreal) title else process },
            isGame = unreal || gameDirs.any { it in path.lowercase() },
            isManga = AppHints.isManga(exe, title),
            detail = "$process.exe",
            running = true,
        )
    }

    private fun installed(lines: List<String>): List<InstalledApp> =
        lines.mapNotNull { line ->
            val (name, loc, icon) = (line.split('\t') + listOf("", "")).take(3).map { it.trim() }
            if (name.isBlank() || name.startsWith("Microsoft Visual C++") || name.contains("Redistributable")) return@mapNotNull null
            val location = loc.trim('"').takeIf { it.isNotBlank() }
            val found = icon.substringBefore(',').trim('"')
                .takeIf { it.endsWith(".exe", true) && skipNames.none { s -> File(it).name.lowercase().contains(s) } }
                ?.let(::File)
                ?: location?.let { guessExe(File(it), name) }
                ?: return@mapNotNull null
            // У игры со своим лаунчером в реестре записан он. Нужна сама игра: у лаунчеров одинаковые имена файлов.
            val game = if ("launcher" in found.name.lowercase()) location?.let { findGame(File(it), name) } else null
            if (game == null && found.name.equals(Presets.GENERIC_LAUNCHER, ignoreCase = true)) return@mapNotNull null
            val exe = game ?: found
            val path = (location ?: exe.parent ?: "").lowercase()
            // Игры из библиотеки Steam распознаются сборщиком сами — в списке они только мешают.
            if ("steamapps" in path) return@mapNotNull null
            InstalledApp(
                packageName = "exe:" + exe.name.lowercase(),
                label = name,
                isGame = game != null || gameDirs.any { it in path },
                isManga = AppHints.isManga(exe.name, name),
                detail = exe.name,
            )
        }

    /**
     * Игра где-то внутри папки лаунчера: Unreal кладёт `…-Win64-Shipping.exe`, Unity — `Игра.exe` рядом с `Игра_Data`.
     * Название должно встретиться в пути: в одной папке (HoYoPlay) бывает несколько игр.
     */
    internal fun findGame(dir: File, name: String): File? {
        val key = name.lowercase().filter { it.isLetterOrDigit() }.ifEmpty { return null }
        return dir.walkTopDown().maxDepth(6).filter { f ->
            f.name.endsWith(".exe", true) &&
                (f.name.endsWith("-Win64-Shipping.exe", true) || File(f.parentFile, f.nameWithoutExtension + "_Data").isDirectory) &&
                key in f.relativeTo(dir).path.lowercase().filter { it.isLetterOrDigit() }
        }.firstOrNull()
    }

    /** Самый вероятный главный exe в папке установки: совпадает с названием или самый крупный. */
    private fun guessExe(dir: File, name: String): File? {
        val exes = dir.listFiles { f -> f.isFile && f.name.endsWith(".exe", true) }?.filter { f -> skipNames.none { f.name.lowercase().contains(it) } }
            ?: return null
        val key = name.lowercase().filter { it.isLetterOrDigit() }
        return exes.firstOrNull { it.nameWithoutExtension.lowercase().filter { c -> c.isLetterOrDigit() } in key } ?: exes.maxByOrNull { it.length() }
    }

    private fun linux(): List<InstalledApp> {
        val dirs = listOf("/usr/share/applications", "/var/lib/flatpak/exports/share/applications", System.getProperty("user.home") + "/.local/share/applications")
        return dirs.flatMap { d -> File(d).listFiles { f -> f.name.endsWith(".desktop") }?.toList().orEmpty() }.mapNotNull { f ->
            val entries = f.readLines().takeWhile { !it.startsWith("[") || it == "[Desktop Entry]" }
                .mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
            if (entries["NoDisplay"] == "true" || entries["Type"] != "Application") return@mapNotNull null
            val name = entries["Name"] ?: return@mapNotNull null
            val exec = entries["Exec"]?.split(' ')?.firstOrNull { !it.contains('=') && it != "env" }?.substringAfterLast('/') ?: return@mapNotNull null
            InstalledApp("exe:" + exec.lowercase(), name, entries["Categories"]?.contains("Game") == true, AppHints.isManga(exec, name), exec)
        }
    }

    private fun run(vararg cmd: String): String? = runCatching {
        val p = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader(Charsets.UTF_8).readText()
        p.waitFor(20, TimeUnit.SECONDS)
        text
    }.getOrNull()
}
