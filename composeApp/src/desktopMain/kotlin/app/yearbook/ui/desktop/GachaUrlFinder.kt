package app.yearbook.ui.desktop

import app.yearbook.collector.hoyo.HoyoGame
import java.io.File
import java.nio.file.Files

/**
 * Ссылки на историю круток из файлов установленных игр (то же, что делает tools/hoyo-gacha-url.ps1). Ничего не отправляет.
 * HoYoverse: путь к игре — из её лога в LocalLow, ссылка — последняя getGachaLog в webCaches/<версия>/Cache/Cache_Data/data_2.
 * Wuthering Waves: ссылка в Client.log внутри папки игры.
 */
object GachaUrlFinder {
    private val DATA_DIR = Regex("""([A-Za-z]:[\\/][^\r\n:]*?_Data)[\\/]""")
    private val VDF_PATH = Regex(""""path"\s+"([^"]+)"""")
    private val REG_PATH = Regex("""Install(?:Path|Location)\s+REG_SZ\s+(.+)""")
    private val LOG_NAME = Regex("""Client.*\.log""")

    /** Папки Wuthering Waves: библиотеки Steam, сведения об установке в реестре, обычные места на всех дисках. */
    private fun wuwaDirs(steamRoots: List<File>): List<File> {
        val libraries = steamRoots.flatMap { root ->
            val vdf = File(root, "steamapps/libraryfolders.vdf")
            listOf(root) + runCatching { VDF_PATH.findAll(vdf.readText()).map { File(it.groupValues[1].replace("\\\\", "\\")) }.toList() }.getOrDefault(emptyList())
        }
        val steam = libraries.map { File(it, "steamapps/common/Wuthering Waves") }
        val installed = listOf(
            "HKLM\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall", "HKLM\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
            "HKCU\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall",
        ).flatMap { key ->
            runCatching {
                val p = ProcessBuilder("reg", "query", key, "/s", "/f", "Wuthering Waves", "/d").redirectErrorStream(true).start()
                p.inputStream.bufferedReader().readLines().mapNotNull { REG_PATH.find(it)?.groupValues?.get(1)?.trim()?.let(::File) }
            }.getOrDefault(emptyList())
        }
        val roots = File.listRoots().toList() + listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)")).map(::File)
        val scanned = roots.flatMap { r ->
            val lvl1 = r.listFiles().orEmpty().filter { it.isDirectory }
            lvl1 + lvl1.filter { it.name.contains("Games", true) || it.name.contains("Kuro", true) || it.name.contains("Wuthering", true) || it.name.equals("Epic Games", true) }
                .flatMap { it.listFiles().orEmpty().filter(File::isDirectory) }
        }.filter { it.name.replace(" ", "").contains("WutheringWaves", true) }
        return (steam + installed + scanned).filter { it.isDirectory }.distinctBy { it.absolutePath.lowercase() }
    }

    /** Свежая ссылка: игра режет лог по 20 МБ, поэтому она может лежать и в Client-backup-*.log — идём от новых к старым. */
    private fun findWuwa(dirs: List<File>): String? = dirs
        .flatMap { d -> listOf("Wuthering Waves Game/Client/Saved/Logs", "Client/Saved/Logs").map { File(d, it) } }
        .flatMap { it.listFiles().orEmpty().toList() }
        .filter { it.isFile && LOG_NAME.matches(it.name) }
        .sortedByDescending { it.lastModified() }.take(MAX_LOGS)
        .firstNotNullOfOrNull { f ->
            runCatching { HoyoGame.findUrl(HoyoGame.decodeWuwaLog(readShared(f))) }.getOrNull()?.takeIf { HoyoGame.ofUrl(it) == HoyoGame.WUWA }
        }

    /** Папки …_Data установленной игры HoYoverse — из её логов. */
    private fun hoyoDirs(game: HoyoGame): List<File> {
        val localLow = File(System.getProperty("user.home"), "AppData/LocalLow")
        return game.logs.map { File(localLow, it) }.filter { it.isFile }
            .mapNotNull { log -> runCatching { log.readText(Charsets.UTF_8) }.getOrNull()?.let { DATA_DIR.find(it)?.groupValues?.get(1) }?.let(::File) }
            .filter { it.isDirectory }
    }

    private fun findHoyo(dirs: List<File>): String? =
        dirs.mapNotNull { data ->
                File(data, "webCaches").listFiles().orEmpty()
                    .map { File(it, "Cache/Cache_Data/data_2") }.filter { it.isFile }
                    .maxByOrNull { it.lastModified() }
            }
            .sortedByDescending { it.lastModified() }
            .firstNotNullOfOrNull { f -> HoyoGame.findUrl(String(readShared(f), Charsets.ISO_8859_1)) }

    /**
     * Пока история открыта, игра держит кэш с правом удаления: прочитать его может только тот, кто разрешает
     * общий доступ на удаление. Files (NIO) разрешает, а File.readBytes/copyTo на Java 17 — нет и падает.
     */
    internal fun readShared(f: File): ByteArray = Files.readAllBytes(f.toPath())

    /** Ссылки всех установленных игр; ошибка — игра есть, но ссылки нет (текст объясняет почему). */
    fun findAll(steamRoots: List<File>): Map<HoyoGame, Result<String>> = HoyoGame.entries.mapNotNull { g ->
        val dirs = if (g == HoyoGame.WUWA) wuwaDirs(steamRoots) else hoyoDirs(g)
        if (dirs.isEmpty()) null else g to runCatching {
            val url = try {
                if (g == HoyoGame.WUWA) findWuwa(dirs) else findHoyo(dirs)
            } catch (e: java.io.IOException) {
                error("не удалось прочитать файлы игры (${e.message ?: e::class.simpleName})")
            }
            url ?: error("ссылка не найдена — откройте историю круток в игре")
        }
    }.toMap()

    private const val MAX_LOGS = 12
}
