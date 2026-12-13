package app.yearbook.sync

import app.yearbook.core.SecureRandom
import app.yearbook.core.Crypto
import app.yearbook.core.toHex
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import kotlin.io.encoding.Base64
import kotlin.random.Random

/** HTTP-API relay-сервера: упорядоченный журнал непрозрачных блобов в «пространстве». */
interface RelayApi {
    /** Возвращает присвоенный сервером монотонный id. */
    suspend fun push(space: String, blob: ByteArray): Long
    suspend fun pull(space: String, after: Long, limit: Int): List<Pair<Long, ByteArray>>
}

/**
 * Настройки relay: адрес и ключ пространства. Передаются на другие устройства ссылкой/QR
 * `yearbook://relay?u=<url>&k=<key>`. Идентификатор пространства на сервере выводится из ключа,
 * поэтому сервер не знает ключ и не может расшифровать данные.
 */
data class RelayConfig(val url: String, val key: ByteArray) {
    val spaceId: String = Crypto.hkdf(key, ByteArray(0), "yearbook-relay-space".encodeToByteArray(), 16).toHex()
    internal val encryptionKey: ByteArray = Crypto.hkdf(key, ByteArray(0), "yearbook-relay-aead".encodeToByteArray(), 32)

    fun toUri(): String = "yearbook://relay?u=${url}&k=${Base64.UrlSafe.encode(key).trimEnd('=')}"

    companion object {
        fun generate(url: String, random: Random = SecureRandom) = RelayConfig(url.trimEnd('/'), random.nextBytes(32))

        fun parse(uri: String): RelayConfig? {
            if (!uri.startsWith("yearbook://relay?")) return null
            val p = uri.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=', "") }
            val key = p["k"]?.let {
                runCatching { Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(it) }.getOrNull()
            } ?: return null
            return RelayConfig(p["u"] ?: return null, key).takeIf { key.size == 32 }
        }
    }

    override fun equals(other: Any?) = other is RelayConfig && other.url == url && other.key.contentEquals(key)
    override fun hashCode() = url.hashCode()
}

class RelayReport(val pushed: Int, val pulledBlobs: Int, val applied: ApplyResult)

/**
 * Синхронизация через relay. Каждое устройство выкладывает только изменения своего происхождения
 * (свой origin_device_id), поэтому транзитивная пересылка не нужна: все читают всех.
 * Курсоры хранятся в local_state: сколько своих seq уже выложено и до какого блоба дочитано.
 */
class RelaySync(
    private val sql: SqlPort,
    private val engine: SyncEngine,
    private val deviceId: String,
    private val config: RelayConfig,
    private val random: Random = SecureRandom,
) {
    suspend fun syncOnce(api: RelayApi, batchSize: Int = SyncProtocol.BATCH_SIZE): RelayReport {
        var pushed = 0
        while (true) {
            val after = cursor(KEY_PUSHED)
            val own = sql.query(
                "SELECT origin_device_id, origin_seq, hlc, entity, entity_id, payload FROM change_log " +
                    "WHERE origin_device_id = ? AND origin_seq > ? ORDER BY origin_seq LIMIT ?",
                listOf(deviceId, after, batchSize.toLong()),
            ) { Change(it.string(0)!!, it.long(1)!!, it.long(2)!!, it.string(3)!!, it.string(4)!!, it.bytes(5)!!) }
            if (own.isEmpty()) break
            api.push(config.spaceId, seal(SyncProtocol.encode(SyncProtocol.Batch(own))))
            setCursor(KEY_PUSHED, own.last().originSeq)
            pushed += own.size
        }

        var blobs = 0
        var applied = 0
        var duplicate = 0
        var stale = 0
        val failed = ArrayList<String>()
        while (true) {
            val page = api.pull(config.spaceId, cursor(KEY_PULLED), 50)
            if (page.isEmpty()) break
            for ((id, blob) in page) {
                val batch = open(blob)?.let { SyncProtocol.decode(it) } as? SyncProtocol.Batch
                if (batch != null) {
                    val foreign = batch.changes.filter { it.originDeviceId != deviceId }
                    engine.apply(foreign).let { applied += it.applied; duplicate += it.skippedDuplicate; stale += it.staleIgnored; failed += it.failed }
                } else {
                    failed += "relay blob $id: не расшифровался (другой ключ пространства?)"
                }
                setCursor(KEY_PULLED, id)
                blobs++
            }
        }
        return RelayReport(pushed, blobs, ApplyResult(applied, duplicate, stale, failed))
    }

    /** Есть ли свои изменения, которых ещё нет на сервере. Сеть не нужна. */
    fun hasUnsent(): Boolean {
        val last = sql.queryOne("SELECT MAX(origin_seq) FROM change_log WHERE origin_device_id = ?", listOf(deviceId)) { it.long(0) } ?: 0L
        return last > cursor(KEY_PUSHED)
    }

    private fun seal(plain: ByteArray): ByteArray {
        val nonce = random.nextBytes(12)
        return nonce + Crypto.seal(config.encryptionKey, nonce, plain, config.spaceId.encodeToByteArray())
    }

    private fun open(blob: ByteArray): ByteArray? {
        if (blob.size < 28) return null
        return Crypto.open(config.encryptionKey, blob.copyOf(12), blob.copyOfRange(12, blob.size), config.spaceId.encodeToByteArray())
    }

    private fun cursor(key: String): Long =
        sql.queryOne("SELECT CAST(value AS INTEGER) FROM local_state WHERE key = ?", listOf("$key:${config.spaceId}")) { it.long(0) } ?: 0L

    private fun setCursor(key: String, value: Long) {
        sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf("$key:${config.spaceId}", value.toString()),
        )
    }

    private companion object {
        const val KEY_PUSHED = "relay_pushed_seq"
        const val KEY_PULLED = LocalKeys.RELAY_PULLED
    }
}
