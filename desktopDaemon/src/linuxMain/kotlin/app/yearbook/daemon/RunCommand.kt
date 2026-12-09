package app.yearbook.daemon

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import platform.posix.fgets
import platform.posix.pclose
import platform.posix.popen

/** Запуск утилиты и чтение stdout (адаптеры активного окна на Linux, вспомогательные команды). */
fun runCommand(command: String, maxBytes: Int = 1 shl 20): String? = memScoped {
    val pipe = popen(command, "r") ?: return@memScoped null
    val out = StringBuilder()
    val buf = allocArray<ByteVar>(4096)
    while (out.length < maxBytes) {
        val line = fgets(buf, 4096, pipe) ?: break
        out.append(line.toKString())
    }
    val status = pclose(pipe)
    if (status != 0) null else out.toString()
}
