package app.yearbook.ui.desktop

import app.yearbook.log.Log
import app.yearbook.update.AppRelease
import app.yearbook.update.AppUpdates
import app.yearbook.update.ReleaseAsset
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Установка новой версии поверх этой. Работающая программа не может заменить свои файлы, поэтому порядок такой:
 * скачать и проверить файл → запустить `update.ps1` / `update.sh` → закрыть демон и окно → скрипт меняет файлы и
 * открывает приложение снова. Данные лежат отдельно ([DataDir]) и не трогаются. При ошибке скрипт возвращает старые файлы.
 */
class Updater(private val updates: AppUpdates, private val quitApp: () -> Unit) {
    /** Как установлено приложение: своя папка (архив, installDesktop) или системный пакет. */
    private enum class Kind(val mode: String, val windowsSuffix: String, val linuxSuffix: String) {
        FOLDER("folder", "-windows-x64-portable.zip", "-linux-x64.tar.gz"),
        MSI("msi", "-windows-x64.msi", ""),
        DEB("deb", "", "-linux-x64.deb"),
        RPM("rpm", "", "-linux-x64.rpm"),
    }

    private val windows = System.getProperty("os.name").startsWith("Windows")

    /** Папка программы; null — запуск из Gradle, обновлять нечего. */
    private val root: File? = System.getProperty("jpackage.app-path")?.let(::File)
        ?.let { if (windows) it.parentFile else it.parentFile?.parentFile }?.takeIf { daemonIn(it).isFile }
    private val downloads = File(DataDir.path, "updates")
    private val result = File(downloads, "result.txt")
    private val work get() = File(root, ".update")

    private fun daemonIn(dir: File) = File(dir, if (windows) "app/resources/yearbook-daemon.exe" else "lib/app/resources/yearbook-daemon")

    private val kind: Kind? by lazy {
        val dir = root ?: return@lazy null
        when {
            isWritable(dir) -> Kind.FOLDER
            windows -> Kind.MSI
            owns("dpkg", "-S", dir) -> Kind.DEB
            owns("rpm", "-qf", dir) -> Kind.RPM
            else -> null
        }
    }

    /** Права проверяются делом: `canWrite` в Windows смотрит только на атрибут «только чтение». */
    private fun isWritable(dir: File) = try {
        File.createTempFile("yearbook", ".tmp", dir).delete()
    } catch (_: IOException) { false }

    private fun owns(vararg command: Any) = runCatching {
        val p = ProcessBuilder(command.map { it.toString() }).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
        p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0
    }.getOrDefault(false)

    /** Файл этой версии, который можно поставить поверх; null — только вручную со страницы релиза. */
    fun asset(release: AppRelease): ReleaseAsset? =
        kind?.let { release.asset(if (windows) it.windowsSuffix else it.linuxSuffix) }?.takeIf { it.sha256 != null && updates.isTrusted(it) }

    /** Скачать, проверить и закрыть приложение для замены файлов. [progress] — доля от 0 до 1. */
    suspend fun install(release: AppRelease, progress: (Float) -> Unit) {
        val dir = checkNotNull(root)
        val kind = checkNotNull(kind)
        val asset = checkNotNull(asset(release)) { "Для этой системы нет файла обновления" }
        result.delete()
        Log.i("update", "обновление до ${release.version}: ${asset.name}, установка — $kind")
        val file = try {
            download(asset, progress).also { Log.i("update", "скачано и проверено (SHA-256): ${it.length()} байт") }
        } catch (e: Exception) {
            Log.e("update", "не удалось скачать", e); throw e
        }
        if (kind == Kind.FOLDER) unpack(file, dir)
        startScript(kind, dir, file)
        Log.i("update", "скрипт замены запущен, приложение закрывается")
        quitApp()
    }

    private suspend fun download(asset: ReleaseAsset, progress: (Float) -> Unit): File {
        downloads.mkdirs()
        val target = File(downloads, File(asset.name).name)
        if (target.isFile && sha256(target) == asset.sha256) return target
        downloads.listFiles()?.forEach { it.delete() } // прежние версии и недокачанное
        val part = File(downloads, target.name + ".part")
        val digest = MessageDigest.getInstance("SHA-256")
        var done = 0L
        part.outputStream().use { out ->
            updates.download(asset) { bytes, n ->
                out.write(bytes, 0, n)
                digest.update(bytes, 0, n)
                done += n
                if (asset.size > 0) progress((done.toFloat() / asset.size).coerceAtMost(1f))
            }
        }
        if (hex(digest) != asset.sha256) { part.delete(); error("Файл скачался с ошибкой, попробуйте ещё раз") }
        check(part.renameTo(target)) { "Не удалось сохранить ${target.name}" }
        return target
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { s -> val b = ByteArray(64 * 1024); while (true) { val n = s.read(b); if (n < 0) break; digest.update(b, 0, n) } }
        return hex(digest)
    }

    private fun hex(d: MessageDigest) = d.digest().joinToString("") { "%02x".format(it) }

    /** Новая версия распаковывается рядом со старой: замена — переименование на том же диске, быстрое и обратимое. */
    private fun unpack(archive: File, dir: File) {
        val fresh = File(work, "new")
        check(!work.exists() || work.deleteRecursively()) { "Не удалось очистить ${work.path}" }
        fresh.mkdirs()
        if (windows) unzip(archive, fresh) else {
            val p = ProcessBuilder("tar", "-xzf", archive.path, "--strip-components=1", "-C", fresh.path).inheritIO().start()
            check(p.waitFor() == 0) { "Не удалось распаковать обновление" }
        }
        check(daemonIn(fresh).isFile && dir.isDirectory) { "В архиве нет приложения" }
    }

    private fun startScript(kind: Kind, dir: File, file: File) {
        val name = if (windows) "update.ps1" else "update.sh"
        val script = File(downloads, name)
        javaClass.getResourceAsStream("/$name")!!.use { s -> script.outputStream().use { s.copyTo(it) } }
        val command = if (windows) listOf(
            "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-WindowStyle", "Hidden", "-File", script.path,
            "-Mode", kind.mode, "-Root", dir.path, "-Work", work.path, "-Package", file.path, "-Result", result.path,
        ) else listOf("setsid", "sh", script.path, kind.mode, dir.path, work.path, file.path, result.path)
        // Рабочая папка — не папка программы: иначе скрипт сам держал бы её занятой.
        ProcessBuilder(command).directory(downloads).redirectErrorStream(true).redirectOutput(File(downloads, "update.log")).start()
    }

    /**
     * Итог прошлого обновления для показа при запуске и уборка после него. null — обновления не было.
     * Старая версия удаляется только здесь, когда новая уже открылась.
     */
    fun finish(): String? {
        val text = result.takeIf { it.isFile }?.readText()?.trim() ?: return null
        // Вывод скрипта замены — в журнал: после удачи папка загрузок удаляется вместе с ним.
        val script = File(downloads, "update.log").takeIf { it.isFile }?.readText()?.trim()?.takeLast(4000)
        if (text == "ok") Log.i("update", "обновление завершено: ${updates.current}")
        else Log.w("update", "обновление не удалось: $text" + (script?.let { "\n$it" } ?: ""))
        result.delete()
        root?.let { work.deleteRecursively() }
        if (text == "ok") downloads.deleteRecursively()
        return when {
            text == "ok" -> "Yearbook обновлён" + (updates.current?.let { " до версии $it" } ?: "")
            text == "busy" -> "Не удалось обновиться: приложение не закрылось за минуту. Попробуйте ещё раз."
            // 1602 — отказ в окне Windows, 126 — отказ в окне пароля Linux.
            text == "installer 1602" || text == "installer 126" -> "Обновление отменено"
            text.startsWith("installer") -> "Не удалось обновиться: установщик вернул код ${text.substringAfter(' ')}"
            else -> "Не удалось обновиться, осталась прежняя версия. ${text.substringAfter(' ', "")}".trim()
        }
    }

    companion object {
        /** Распаковать архив без его верхней папки (`yearbook-ui/`). */
        fun unzip(archive: File, target: File) {
            val base = target.canonicalFile.toPath()
            ZipFile(archive).use { zip ->
                for (e in zip.entries()) {
                    val name = e.name.replace('\\', '/').substringAfter('/', "")
                    if (name.isEmpty()) continue
                    val file = File(target, name).canonicalFile
                    check(file.toPath().startsWith(base)) { "Недопустимый путь в архиве: ${e.name}" }
                    if (e.isDirectory) { file.mkdirs(); continue }
                    file.parentFile.mkdirs()
                    zip.getInputStream(e).use { s -> file.outputStream().use { s.copyTo(it) } }
                }
            }
        }
    }
}
