package app.yearbook.sync

import app.yearbook.core.SecureRandom
import kotlin.io.encoding.Base64
import kotlin.random.Random

/**
 * Ссылка сопряжения: показывается QR-кодом (телефон сканирует) или копируется текстом (ПК ↔ ноутбук).
 * Несёт полный 256-битный секрет, поэтому подобрать его по перехваченному рукопожатию нельзя.
 * Код живёт, пока открыт экран сопряжения; после первого успешного обмена секрет сохраняется в sync_peer.
 */
data class PairingOffer(val deviceId: String, val host: String, val port: Int, val secret: ByteArray) {

    fun toUri(): String =
        "$SCHEME://pair?d=$deviceId&h=$host&p=$port&s=${Base64.UrlSafe.encode(secret).trimEnd('=')}"

    companion object {
        const val SCHEME = "yearbook"

        fun create(deviceId: String, host: String, port: Int, random: Random = SecureRandom) =
            PairingOffer(deviceId, host, port, random.nextBytes(32))

        fun parse(uri: String): PairingOffer? {
            if (!uri.startsWith("$SCHEME://pair?")) return null
            val params = uri.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val secret = params["s"]?.let {
                runCatching { Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(it) }.getOrNull()
            } ?: return null
            if (secret.size != 32) return null
            return PairingOffer(
                deviceId = params["d"] ?: return null,
                host = params["h"] ?: return null,
                port = params["p"]?.toIntOrNull() ?: return null,
                secret = secret,
            )
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PairingOffer && other.deviceId == deviceId && other.host == host && other.port == port && other.secret.contentEquals(secret)

    override fun hashCode(): Int = deviceId.hashCode() * 31 + port
}

/** Анонс устройства в LAN по UDP broadcast: «я здесь, мой WebSocket на таком порту». */
data class Announcement(val deviceId: String, val name: String, val port: Int) {
    fun encode(): ByteArray = "$PREFIX|$deviceId|$port|$name".encodeToByteArray()

    companion object {
        private const val PREFIX = "YEARBOOK1"
        const val DISCOVERY_PORT = 47811
        const val DEFAULT_SYNC_PORT = 47810

        fun decode(bytes: ByteArray): Announcement? {
            val parts = bytes.decodeToString().split('|', limit = 4)
            if (parts.size != 4 || parts[0] != PREFIX) return null
            return Announcement(parts[1], parts[3], parts[2].toIntOrNull() ?: return null)
        }
    }
}
