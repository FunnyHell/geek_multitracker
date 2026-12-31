package app.yearbook.collector.process

/**
 * Установленные игры Steam: `steamapps/appmanifest_*.acf` во всех библиотеках. По манифесту папка игры
 * (`steamapps/common/<dir>`) превращается в appid и название из Steam — без него игра заводилась бы по имени папки
 * и не совпала бы с той же игрой из Steam (дубль).
 *
 * Где искать библиотеки: корни Steam ([roots]), их `libraryfolders.vdf`, а также библиотека, в которой лежит
 * запущенная игра: Steam может стоять где угодно, а путь к игре его выдаёт. Список перечитывается раз в
 * [ttlMs], а при промахе (игру только что поставили) — не чаще раза в [missRetryMs].
 */
class SteamLibraryIndex(
    private val roots: () -> List<String>,
    private val read: (String) -> String?,
    private val list: (String) -> List<String>,
    private val nowMs: () -> Long,
    private val ttlMs: Long = 600_000,
    private val missRetryMs: Long = 60_000,
) {
    private var byDir: Map<String, SteamInstall> = emptyMap()
    private var scanned: Set<String> = emptySet()
    private val hinted = LinkedHashSet<String>()
    private var scannedAt = Long.MIN_VALUE / 2

    /** [library] — папка библиотеки (то, что до `/steamapps/`), [installDir] — папка игры в `steamapps/common`. */
    fun find(library: String, installDir: String): SteamInstall? {
        val lib = norm(library)
        val now = nowMs()
        val newLibrary = hinted.add(lib) && lib !in scanned
        if (newLibrary || now - scannedAt >= ttlMs) rescan(now)
        byDir[installDir.lowercase()]?.let { return it }
        if (now - scannedAt >= missRetryMs) rescan(now)
        return byDir[installDir.lowercase()]
    }

    private fun rescan(now: Long) {
        val folders = LinkedHashSet<String>()
        for (r in roots().map(::norm) + hinted) {
            folders += r
            read("$r/steamapps/libraryfolders.vdf")?.let(AcfParser::libraryFolders)?.forEach { folders += norm(it) }
        }
        val map = HashMap<String, SteamInstall>()
        for (f in folders) for (name in list("$f/steamapps")) {
            if (name.startsWith("appmanifest_") && name.endsWith(".acf")) read("$f/steamapps/$name")?.let(AcfParser::parse)?.let { map[it.installDir.lowercase()] = it }
        }
        byDir = map
        scanned = folders
        scannedAt = now
    }

    private fun norm(path: String) = path.replace('\\', '/').trimEnd('/')
}
