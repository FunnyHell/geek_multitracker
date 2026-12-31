package app.yearbook.daemon

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_NOFOLLOW
import platform.posix.O_TRUNC
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.errno
import platform.posix.fchmod
import platform.posix.mkdir
import platform.posix.open
import platform.posix.strerror
import platform.posix.write
import kotlinx.cinterop.toKString

private val OWNER_ONLY = "600".toUInt(8)
private val OWNER_ONLY_DIR = "700".toUInt(8)

/**
 * Файл, который могут читать только мы (токен демона, хранилище секретов). Права задаются при создании:
 * запись, а потом `chmod` оставляла бы окно, в котором файл с секретом открыт другим пользователям системы.
 * У существующего файла права исправляются до записи — он мог остаться от старой версии с 0644.
 */
fun writePrivate(path: String, bytes: ByteArray) {
    path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let(::ensurePrivateDir)
    val fd = open(path, O_WRONLY or O_CREAT or O_TRUNC or O_NOFOLLOW or O_CLOEXEC, OWNER_ONLY)
    if (fd < 0) error("не удалось открыть $path: ${strerror(errno)?.toKString()}")
    try {
        if (fchmod(fd, OWNER_ONLY) != 0) error("не удалось ограничить права $path: ${strerror(errno)?.toKString()}")
        var done = 0
        bytes.usePinned { pinned ->
            while (done < bytes.size) {
                val n = write(fd, pinned.addressOf(done), (bytes.size - done).convert()).toInt()
                if (n < 0) error("не удалось записать $path: ${strerror(errno)?.toKString()}")
                done += n
            }
        }
    } finally {
        close(fd)
    }
}

/** Новая папка под такие файлы создаётся с правами 0700. Существующую не трогаем: это может быть общая папка данных. */
private fun ensurePrivateDir(dir: String) {
    if (Files.exists(dir)) return
    dir.substringBeforeLast('/', "").takeIf { it.isNotEmpty() && !Files.exists(it) }?.let { Files.createDirs(it) }
    if (mkdir(dir, OWNER_ONLY_DIR) != 0 && !Files.exists(dir)) error("не удалось создать $dir: ${strerror(errno)?.toKString()}")
}
