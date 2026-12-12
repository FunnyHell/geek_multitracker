package app.yearbook.sync

import app.yearbook.core.SecureRandom
import app.yearbook.core.Crypto
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlin.random.Random

/** Двунаправленный канал бинарных кадров: WebSocket, relay или очередь в тестах. */
interface FrameChannel {
    suspend fun send(frame: ByteArray)
    suspend fun receive(): ByteArray
}

class SyncProtocolException(message: String) : Exception(message)

object SyncProtocol {
    const val VERSION: Int = 1
    const val BATCH_SIZE: Int = 500

    private const val M_HELLO = 1
    private const val M_PROOF = 2
    private const val M_VECTOR = 3
    private const val M_BATCH = 4
    private const val M_DONE = 5
    private const val M_ERROR = 6

    sealed interface Message
    class Hello(val version: Int, val deviceId: String, val displayName: String, val nonce: ByteArray, val proof: ByteArray?) : Message
    class Proof(val proof: ByteArray) : Message
    class Vector(val vector: VersionVector) : Message
    class Batch(val changes: List<Change>) : Message
    data object Done : Message
    class Failure(val reason: String) : Message

    fun encode(m: Message): ByteArray = ByteWriter().apply {
        when (m) {
            is Hello -> {
                byte(M_HELLO); varint(m.version.toLong()); string(m.deviceId); string(m.displayName); bytes(m.nonce)
                bytes(m.proof ?: ByteArray(0))
            }
            is Proof -> { byte(M_PROOF); bytes(m.proof) }
            is Vector -> {
                byte(M_VECTOR); varint(m.vector.size.toLong())
                for ((k, v) in m.vector) { string(k); varint(v) }
            }
            is Batch -> {
                byte(M_BATCH); varint(m.changes.size.toLong())
                for (c in m.changes) {
                    string(c.originDeviceId); varint(c.originSeq); long64(c.hlc); string(c.entity); string(c.entityId)
                    bytes(c.payload)
                }
            }
            Done -> byte(M_DONE)
            is Failure -> { byte(M_ERROR); string(m.reason) }
        }
    }.toByteArray()

    fun decode(bytes: ByteArray): Message {
        val r = ByteReader(bytes)
        return when (val type = r.byte()) {
            M_HELLO -> Hello(r.varint().toInt(), r.string(), r.string(), r.bytes(), r.bytes().takeIf { it.isNotEmpty() })
            M_PROOF -> Proof(r.bytes())
            M_VECTOR -> Vector(buildMap { repeat(r.varint().toInt()) { put(r.string(), r.varint()) } })
            M_BATCH -> Batch(List(r.varint().toInt()) { Change(r.string(), r.varint(), r.long64(), r.string(), r.string(), r.bytes()) })
            M_DONE -> Done
            M_ERROR -> Failure(r.string())
            else -> throw SyncProtocolException("Неизвестный тип сообщения $type")
        }
    }

    internal fun proof(secret: ByteArray, role: String, clientNonce: ByteArray, serverNonce: ByteArray): ByteArray =
        Crypto.hmacSha256(secret, role.encodeToByteArray() + clientNonce + serverNonce)
}

/**
 * Шифрованный канал поверх [FrameChannel]: ChaCha20-Poly1305, отдельный ключ на каждое направление
 * (HKDF от общего секрета и обоих nonce рукопожатия), nonce кадра — счётчик. Повтор, перестановка или
 * подмена кадра ломают тег, и сессия обрывается.
 */
class SecureChannel(
    private val raw: FrameChannel,
    secret: ByteArray,
    clientNonce: ByteArray,
    serverNonce: ByteArray,
    isClient: Boolean,
) {
    private val salt = clientNonce + serverNonce
    private val c2s = Crypto.hkdf(secret, salt, "yearbook-sync-v1 c2s".encodeToByteArray(), 32)
    private val s2c = Crypto.hkdf(secret, salt, "yearbook-sync-v1 s2c".encodeToByteArray(), 32)
    private val sendKey = if (isClient) c2s else s2c
    private val recvKey = if (isClient) s2c else c2s
    private var sendCounter = 0L
    private var recvCounter = 0L

    private fun nonce(counter: Long) = ByteArray(12) { if (it < 8) (counter ushr (8 * it)).toByte() else 0 }

    suspend fun send(m: SyncProtocol.Message) {
        raw.send(Crypto.seal(sendKey, nonce(sendCounter++), SyncProtocol.encode(m)))
    }

    suspend fun receive(): SyncProtocol.Message {
        val plain = Crypto.open(recvKey, nonce(recvCounter++), raw.receive())
            ?: throw SyncProtocolException("Кадр не прошёл проверку подлинности")
        return SyncProtocol.decode(plain)
    }
}

/** Что сессия узнала о пире: нужно, чтобы сохранить его в sync_peer после первого сопряжения. */
class PeerInfo(val deviceId: String, val displayName: String, val secret: ByteArray)

class SyncReport(val peer: PeerInfo, val sent: Int, val received: ApplyResult)

/**
 * Сессия синхронизации. Обе стороны после рукопожатия симметричны:
 * отправить свой вектор → получить вектор пира → отправить недостающие изменения батчами → Done;
 * параллельно применять входящие батчи до Done пира.
 */
class SyncSession(
    private val engine: SyncEngine,
    private val selfDeviceId: String,
    private val selfName: String,
    private val random: Random = SecureRandom,
) {
    /** Клиент знает, к кому идёт, и его секрет (или секрет сопряжения из QR). */
    suspend fun runClient(raw: FrameChannel, secret: ByteArray): SyncReport {
        val clientNonce = random.nextBytes(32)
        raw.send(SyncProtocol.encode(SyncProtocol.Hello(SyncProtocol.VERSION, selfDeviceId, selfName, clientNonce, null)))
        val hello = SyncProtocol.decode(raw.receive()) as? SyncProtocol.Hello
            ?: throw SyncProtocolException("Ожидалось приветствие сервера")
        checkVersion(hello.version)
        val expected = SyncProtocol.proof(secret, "server", clientNonce, hello.nonce)
        if (hello.proof == null || !Crypto.constantTimeEquals(expected, hello.proof)) {
            throw SyncProtocolException("Сервер не подтвердил общий секрет")
        }
        raw.send(SyncProtocol.encode(SyncProtocol.Proof(SyncProtocol.proof(secret, "client", clientNonce, hello.nonce))))
        val channel = SecureChannel(raw, secret, clientNonce, hello.nonce, isClient = true)
        return exchange(channel, PeerInfo(hello.deviceId, hello.displayName, secret))
    }

    /**
     * Сервер находит секрет по device_id клиента: сохранённый при сопряжении, а для нового устройства —
     * секрет активного кода сопряжения (если пользователь сейчас показывает QR).
     */
    suspend fun runServer(raw: FrameChannel, secretFor: (deviceId: String) -> ByteArray?): SyncReport {
        val hello = SyncProtocol.decode(raw.receive()) as? SyncProtocol.Hello
            ?: throw SyncProtocolException("Ожидалось приветствие клиента")
        if (hello.version != SyncProtocol.VERSION) {
            raw.send(SyncProtocol.encode(SyncProtocol.Failure("Несовместимая версия протокола ${hello.version}")))
            throw SyncProtocolException("Несовместимая версия протокола ${hello.version}")
        }
        val secret = secretFor(hello.deviceId)
        if (secret == null) {
            raw.send(SyncProtocol.encode(SyncProtocol.Failure("Устройство не сопряжено")))
            throw SyncProtocolException("Неизвестное устройство ${hello.deviceId}")
        }
        val serverNonce = random.nextBytes(32)
        raw.send(
            SyncProtocol.encode(
                SyncProtocol.Hello(
                    SyncProtocol.VERSION, selfDeviceId, selfName, serverNonce,
                    SyncProtocol.proof(secret, "server", hello.nonce, serverNonce),
                ),
            ),
        )
        val proof = SyncProtocol.decode(raw.receive()) as? SyncProtocol.Proof
            ?: throw SyncProtocolException("Ожидалось подтверждение клиента")
        val expected = SyncProtocol.proof(secret, "client", hello.nonce, serverNonce)
        if (!Crypto.constantTimeEquals(expected, proof.proof)) throw SyncProtocolException("Клиент не подтвердил общий секрет")
        val channel = SecureChannel(raw, secret, hello.nonce, serverNonce, isClient = false)
        return exchange(channel, PeerInfo(hello.deviceId, hello.displayName, secret))
    }

    private fun checkVersion(v: Int) {
        if (v != SyncProtocol.VERSION) throw SyncProtocolException("Несовместимая версия протокола $v")
    }

    private suspend fun exchange(channel: SecureChannel, peer: PeerInfo): SyncReport {
        channel.send(SyncProtocol.Vector(engine.localVector()))
        val peerVector = (channel.receive() as? SyncProtocol.Vector)?.vector
            ?: throw SyncProtocolException("Ожидался вектор версий")

        // Отправка и приём идут параллельно: при большой первой синхронизации последовательный обмен
        // упёрся бы в заполненные буферы с обеих сторон.
        return coroutineScope {
            val sending = async {
                val cursor = peerVector.toMutableMap()
                var sent = 0
                while (true) {
                    val batch = engine.changesFor(cursor, SyncProtocol.BATCH_SIZE)
                    if (batch.isEmpty()) break
                    channel.send(SyncProtocol.Batch(batch))
                    sent += batch.size
                    for (c in batch) cursor[c.originDeviceId] = maxOf(cursor[c.originDeviceId] ?: 0L, c.originSeq)
                }
                channel.send(SyncProtocol.Done)
                sent
            }
            var applied = 0
            var duplicate = 0
            var stale = 0
            val failed = ArrayList<String>()
            while (true) {
                when (val m = channel.receive()) {
                    is SyncProtocol.Batch -> engine.apply(m.changes).let {
                        applied += it.applied; duplicate += it.skippedDuplicate; stale += it.staleIgnored; failed += it.failed
                    }
                    SyncProtocol.Done -> break
                    is SyncProtocol.Failure -> throw SyncProtocolException(m.reason)
                    else -> throw SyncProtocolException("Неожиданное сообщение")
                }
            }
            SyncReport(peer, sending.await(), ApplyResult(applied, duplicate, stale, failed))
        }
    }
}
