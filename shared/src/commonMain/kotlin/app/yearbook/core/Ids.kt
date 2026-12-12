package app.yearbook.core

import kotlin.random.Random

/**
 * UUID в каноническом текстовом виде (36 символов) — формат колонки id во всех таблицах.
 * UUIDv7 — для событий, созданных на этом устройстве (сортируются по времени).
 * UUIDv5 — для данных, пришедших из облака: одинаковый естественный ключ на любом устройстве
 * даёт одинаковый id, поэтому повторная загрузка схлопывается при синхронизации.
 */
object Ids {

    /** Пространство имён проекта для UUIDv5. */
    private val NAMESPACE: ByteArray = parse("6f1d2c1e-7a0b-4b8e-9d3c-5e2a1f0c9b77")

    fun v7(nowMs: Long, random: Random = Random.Default): String {
        val bytes = random.nextBytes(16)
        for (i in 0 until 6) bytes[i] = (nowMs ushr (40 - 8 * i)).toByte()
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x70).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        return format(bytes)
    }

    fun v5(name: String): String {
        val hash = Hashing.sha1(NAMESPACE + name.encodeToByteArray())
        val bytes = hash.copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x50).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        return format(bytes)
    }

    fun timestampOfV7(id: String): Long = id.replace("-", "").substring(0, 12).toLong(16)

    fun format(bytes: ByteArray): String {
        val hex = bytes.toHex()
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-" +
            "${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }

    fun parse(text: String): ByteArray {
        val hex = text.replace("-", "")
        require(hex.length == 32) { "Не UUID: $text" }
        return ByteArray(16) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    // Детерминированные ключи облачных сущностей. Формат ключа — часть протокола синхронизации:
    // менять нельзя, иначе разные версии приложения начнут создавать дубли.
    fun account(provider: String, externalUserId: String) = v5("account:$provider:$externalUserId")
    fun gameByIgdb(igdbId: Long) = v5("game:igdb:$igdbId")
    fun gameBySteam(appId: Long) = v5("game:steam:$appId")
    fun gameByTitle(platform: String, normalizedTitle: String) = v5("game:title:$platform:$normalizedTitle")
    fun genre(domain: String, normalizedName: String) = v5("genre:$domain:$normalizedName")
    fun link(kind: String, a: String, b: String) = v5("$kind:$a:$b")
    fun androidApp(packageName: String) = v5("android-app:$packageName")
    fun steamSnapshot(accountId: String, appId: Long, localDate: String) = v5("steam-snap:$accountId:$appId:$localDate")
    fun spotify(type: String, spotifyId: String) = v5("spotify-$type:$spotifyId")
    fun playbackContext(uri: String) = v5("context:$uri")
    fun spotifyPlay(accountId: String, playedAtMs: Long) = v5("play:$accountId:$playedAtMs")
    /** Владелец списка аниме и манги без входа в MAL; один на все свои устройства. Строки в integration_account у него нет. */
    val malLocalAccount = account("MAL", "local")
    fun malMedia(kind: String, malId: Long) = v5("mal-$kind:$malId")
    fun malListEntry(accountId: String, mediaId: String) = v5("mal-list:$accountId:$mediaId")
    fun malObservation(accountId: String, mediaId: String, malUpdatedAtMs: Long) =
        v5("mal-obs:$accountId:$mediaId:$malUpdatedAtMs")
    fun lease(scope: String) = v5("lease:$scope")
    fun tag(name: String) = v5("tag:${normalizeTitle(name)}")
}

/** Нормализация названий для сравнения: регистр, диакритика-независимые символы, пробелы, ™®©. */
fun normalizeTitle(title: String): String = title
    .lowercase()
    .replace(Regex("[™®©]"), "")
    .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
    .trim()
