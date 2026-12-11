package app.yearbook.ui.desktop

import app.yearbook.collector.hoyo.HoyoGame
import java.io.File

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
    fun findWuwa(steamRoots: List<File>): String? = wuwaDirs(steamRoots)
        .flatMap { d -> listOf("Wuthering Waves Game/Client/Saved/Logs", "Client/Saved/Logs").map { File(d, it) } }
        .flatMap { it.listFiles().orEmpty().toList() }
        .filter { it.isFile && LOG_NAME.matches(it.name) }
        .sortedByDescending { it.lastModified() }.take(MAX_LOGS)
        .firstNotNullOfOrNull { f ->
            runCatching { HoyoGame.findUrl(HoyoGame.decodeWuwaLog(f.readBytes())) }.getOrNull()?.takeIf { HoyoGame.ofUrl(it) == HoyoGame.WUWA }
        }

    private fun findHoyo(game: HoyoGame): String? {
        val localLow = File(System.getProperty("user.home"), "AppData/LocalLow")
        return game.logs.map { File(localLow, it) }.filter { it.isFile }
            .mapNotNull { log ->
                val data = runCatching { log.readText(Charsets.UTF_8) }.getOrNull()?.let { DATA_DIR.find(it)?.groupValues?.get(1) } ?: return@mapNotNull null
                File(data, "webCaches").listFiles().orEmpty()
                    .map { File(it, "Cache/Cache_Data/data_2") }.filter { it.isFile }
                    .maxByOrNull { it.lastModified() }
            }
            .sortedByDescending { it.lastModified() }
            .firstNotNullOfOrNull { f ->
                // Игра держит файл открытым — читаем копию.
                val tmp = File.createTempFile("yearbook", ".cache")
                try {
                    f.copyTo(tmp, overwrite = true)
                    HoyoGame.findUrl(String(tmp.readBytes(), Charsets.ISO_8859_1))
                } catch (_: Exception) {
                    null
                } finally {
                    tmp.delete()
                }
            }
    }

    /** Ссылки всех найденных игр. */
    fun findAll(steamRoots: List<File>): Map<HoyoGame, String> = HoyoGame.entries.mapNotNull { g ->
        (if (g == HoyoGame.WUWA) findWuwa(steamRoots) else findHoyo(g))?.let { g to it }
    }.toMap()

    private const val MAX_LOGS = 12
}
