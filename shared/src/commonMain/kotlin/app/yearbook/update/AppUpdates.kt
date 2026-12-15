package app.yearbook.update

import app.yearbook.log.Log
import app.yearbook.BuiltInKeys
import app.yearbook.Settings
import app.yearbook.net.Http
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.bool
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.serialization.json.JsonElement

/** Файл релиза. [sha256] считает GitHub при загрузке; без неё приложение файл не установит. */
data class ReleaseAsset(val name: String, val url: String, val size: Long, val sha256: String?)

/** Опубликованная версия приложения. */
data class AppRelease(val version: String, val notes: String, val pageUrl: String, val assets: List<ReleaseAsset>) {
    /** Файл по окончанию имени: `-windows-x64.msi`, `-android.apk`… */
    fun asset(suffix: String): ReleaseAsset? = assets.firstOrNull { it.name.endsWith(suffix) }

    companion object {
        /** Ответ GitHub `releases/latest`; null — черновик, предварительная версия или непонятный тег. */
        fun parse(json: JsonElement): AppRelease? {
            if (json["draft"].bool == true || json["prerelease"].bool == true) return null
            val version = json["tag_name"].str?.removePrefix("v")?.takeIf { AppVersion.parse(it) != null } ?: return null
            return AppRelease(
                version, json["body"].str.orEmpty(), json["html_url"].str.orEmpty(),
                json["assets"].list.mapNotNull { a ->
                    ReleaseAsset(
                        a["name"].str ?: return@mapNotNull null, a["browser_download_url"].str ?: return@mapNotNull null,
                        a["size"].long ?: 0, a["digest"].str?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:")?.lowercase(),
                    )
                },
            )
        }
    }
}

object AppVersion {
    /** «1.0.12» → [1, 0, 12]; сборки без версии и промежуточные («1.0.0-ci.17») — null. */
    fun parse(text: String): List<Int>? = text.split('.').map { it.toIntOrNull() ?: return null }.takeIf { it.size in 2..4 && it.all { n -> n >= 0 } }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate) ?: return false
        val b = parse(current) ?: return false
        for (i in 0 until maxOf(a.size, b.size)) {
            val d = a.getOrElse(i) { 0 }.compareTo(b.getOrElse(i) { 0 })
            if (d != 0) return d > 0
        }
        return false
    }
}

/**
 * Новые версии приложения — релизы на GitHub. Проверяют и демон (уведомление в трее), и окно; результат общий, в `local_state`.
 * Скачивание и установку делает платформа (`Platform.installUpdate`).
 */
class AppUpdates(
    private val settings: Settings,
    private val http: () -> HttpClient,
    private val now: () -> Long,
    /** Версия этой сборки; null — сборка для разработки, ей обновления не предлагаются. */
    val current: String? = BuiltInKeys.appVersion?.takeIf { AppVersion.parse(it) != null },
) {
    /** Адрес сведений о последнем релизе. Другой бывает только в тестах и в отдельной копии данных. */
    var feedUrl: String = FEED

    val auto: Boolean get() = settings.flag(Settings.UPDATE_AUTO, default = true)
    val checkedAt: Long? get() = settings[Settings.UPDATE_CHECKED_AT]?.toLongOrNull()

    /** Найденная раньше версия новее этой; сеть не нужна. */
    fun available(): AppRelease? = settings[Settings.UPDATE_LATEST]
        ?.let { runCatching { AppRelease.parse(Http.json.parseToJsonElement(it)) }.getOrNull() }?.takeIf(::isNewer)

    private fun isNewer(r: AppRelease) = current != null && AppVersion.isNewer(r.version, current)

    /** Спросить GitHub сейчас. null — установлена последняя версия. */
    suspend fun check(): AppRelease? {
        val json = http().get(feedUrl) { header("Accept", "application/vnd.github+json") }.jsonOrThrow("GitHub")
        settings[Settings.UPDATE_LATEST] = json.toString()
        settings[Settings.UPDATE_CHECKED_AT] = now().toString()
        return available().also { Log.i("update", "проверка: ${it?.let { r -> "есть версия ${r.version}" } ?: "установлена последняя ($current)"}") }
    }

    /** Автоматическая проверка: не чаще [maxAgeMs] на устройство, ошибки сети молча ждут следующего раза. */
    suspend fun checkIfStale(maxAgeMs: Long = CHECK_EVERY_MS): AppRelease? {
        if (current == null || !auto) return null
        if (now() - (checkedAt ?: 0) >= maxAgeMs) runCatching { check() }.onFailure { Log.w("update", "проверка обновлений не удалась", it) }
        return available()
    }

    /** Версия, о которой ещё не было уведомления; каждая возвращается один раз. */
    fun takeUnnotified(): AppRelease? {
        val r = available() ?: return null
        if (settings[Settings.UPDATE_NOTIFIED] == r.version) return null
        settings[Settings.UPDATE_NOTIFIED] = r.version
        return r
    }

    /** Файл берётся только из релизов этого репозитория. */
    fun isTrusted(asset: ReleaseAsset): Boolean = feedUrl != FEED || asset.url.startsWith(DOWNLOADS)

    /** Скачать файл релиза по кускам: [write] получает буфер и число байтов в нём. */
    suspend fun download(asset: ReleaseAsset, write: (ByteArray, Int) -> Unit) {
        check(isTrusted(asset)) { "Неизвестный адрес файла: ${asset.url}" }
        http().prepareGet(asset.url) {
            timeout { requestTimeoutMillis = 60 * 60_000L; socketTimeoutMillis = 60_000 }
        }.execute { r ->
            check(r.status.isSuccess()) { "GitHub ответил ${r.status.value}" }
            val channel = r.bodyAsChannel()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = channel.readAvailable(buffer, 0, buffer.size)
                if (n < 0) break
                if (n > 0) write(buffer, n)
            }
        }
    }

    companion object {
        private const val REPO = "FunnyHell/geek_multitracker"
        const val FEED = "https://api.github.com/repos/$REPO/releases/latest"
        private const val DOWNLOADS = "https://github.com/$REPO/releases/download/"
        const val CHECK_EVERY_MS = 6 * 3_600_000L
    }
}
