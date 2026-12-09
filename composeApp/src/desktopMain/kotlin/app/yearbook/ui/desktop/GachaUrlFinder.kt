package app.yearbook.ui.desktop

import app.yearbook.collector.hoyo.HoyoGame
import java.io.File

/**
 * Ссылка на историю круток из веб-кэша игры (то же, что делает tools/hoyo-gacha-url.ps1): путь к игре — из её лога
 * в LocalLow, ссылка — последняя getGachaLog в webCaches/<версия>/Cache/Cache_Data/data_2. Ничего не отправляет.
 */
object GachaUrlFinder {
    private val DATA_DIR = Regex("""([A-Za-z]:[\/][^\r\n:]*?_Data)[\/]""")

    /** Wuthering Waves: ссылка в Client.log внутри папки игры; ищем папку игры на всех дисках (2 уровня). */
    private fun wuwaLogs(): List<File> {
        val roots = File.listRoots().toList() + listOfNotNull(System.getenv("ProgramFiles"), System.getenv("ProgramFiles(x86)")).map(::File)
        val gameDirs = roots.flatMap { r ->
            val lvl1 = r.listFiles().orEmpty().filter { it.isDirectory }
            lvl1 + lvl1.filter { it.name.contains("Games", true) || it.name.contains("Kuro", true) || it.name.contains("Wuthering", true) }
                .flatMap { it.listFiles().orEmpty().filter(File::isDirectory) }
        }.filter { it.name.contains("Wuthering", true) || it.name.contains("WutheringWaves", true) }
        return gameDirs.flatMap { d ->
            listOf("Wuthering Waves Game/Client/Saved/Logs/Client.log", "Client/Saved/Logs/Client.log").map { File(d, it) }
        }.filter { it.isFile }
    }

    fun findWuwa(): String? = wuwaLogs().sortedByDescending { it.lastModified() }.firstNotNullOfOrNull { f ->
        runCatching { HoyoGame.findUrl(f.readText()) }.getOrNull()?.takeIf { HoyoGame.ofUrl(it) == HoyoGame.WUWA }
    }

    fun find(game: HoyoGame? = null): String? {
        if (game == HoyoGame.WUWA) return findWuwa()
        val localLow = File(System.getProperty("user.home"), "AppData/LocalLow")
        return (game?.let(::listOf) ?: HoyoGame.entries).flatMap { g -> g.logs.map { File(localLow, it) } }
            .filter { it.isFile }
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
}
