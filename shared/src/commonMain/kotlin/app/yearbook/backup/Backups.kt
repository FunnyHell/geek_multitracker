package app.yearbook.backup

import app.yearbook.Settings
import app.yearbook.core.Calendar
import app.yearbook.core.WallClock
import app.yearbook.sql.SqlPort

data class BackupInfo(val path: String, val at: Long, val bytes: Long)

/**
 * Локальные копии базы через `VACUUM INTO`: целостный снимок без остановки записи (читающая транзакция),
 * заодно сжатый. Список копий ведём в local_state — общего файлового API в commonMain нет; удаление старых
 * файлов делает платформа ([deleteFile]).
 */
class BackupManager(
    private val sql: SqlPort,
    private val settings: Settings,
    private val clock: WallClock,
    private val deleteFile: (String) -> Unit,
) {
    companion object {
        const val LIST = "backup.list"
        const val KEEP = "backup.keep"
        const val AUTO = "backup.auto"
        const val WEEK_MS = 7 * Calendar.DAY_MS
    }

    fun list(): List<BackupInfo> = settings[LIST].orEmpty().lines().mapNotNull { l ->
        val p = l.split('|')
        if (p.size < 3) null else BackupInfo(p[0], p[1].toLongOrNull() ?: 0, p[2].toLongOrNull() ?: 0)
    }.sortedByDescending { it.at }

    val keep: Int get() = settings[KEEP]?.toIntOrNull()?.coerceIn(1, 50) ?: 5
    val autoEnabled: Boolean get() = settings[AUTO] != "false"

    fun backup(dir: String): BackupInfo {
        val now = clock.nowMs()
        val d = Calendar.localDate(now, clock.utcOffsetMinutes(now))
        val minute = ((now + clock.utcOffsetMinutes(now) * 60_000L) % Calendar.DAY_MS) / 60_000
        fun two(n: Long) = n.toString().padStart(2, '0')
        val name = "yearbook-${d.year}-${two(d.month.toLong())}-${two(d.day.toLong())}-${two(minute / 60)}${two(minute % 60)}.db"
        val path = dir.trimEnd('/', '\\') + "/" + name
        deleteFile(path) // VACUUM INTO не перезаписывает существующий файл
        sql.execute("VACUUM INTO ?", listOf(path))
        val bytes = sql.query("SELECT page_count * page_size FROM pragma_page_count(), pragma_page_size()") { it.long(0) ?: 0 }.firstOrNull() ?: 0
        val info = BackupInfo(path, now, bytes)
        val all = (listOf(info) + list().filter { it.path != path }).sortedByDescending { it.at }
        all.drop(keep).forEach { runCatching { deleteFile(it.path) } }
        save(all.take(keep))
        return info
    }

    /** Автокопия раз в неделю: вызывается при старте приложения. */
    fun autoBackupIfDue(dir: String): BackupInfo? {
        if (!autoEnabled) return null
        val last = list().firstOrNull()?.at ?: 0
        return if (clock.nowMs() - last >= WEEK_MS) backup(dir) else null
    }

    fun delete(b: BackupInfo) {
        runCatching { deleteFile(b.path) }
        save(list().filter { it.path != b.path })
    }

    private fun save(list: List<BackupInfo>) {
        settings[LIST] = list.joinToString("\n") { "${it.path}|${it.at}|${it.bytes}" }.ifEmpty { null }
    }
}
