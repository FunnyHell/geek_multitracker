package app.yearbook.sync.transport

import app.yearbook.log.Log
import app.yearbook.log.LogLevel
import app.yearbook.AppGraph
import app.yearbook.Settings
import app.yearbook.sync.Announcement
import app.yearbook.sync.PairingOffer
import app.yearbook.sync.RelaySync
import app.yearbook.sync.SyncReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.concurrent.Volatile

/**
 * Оркестрация синхронизации для процесса-коллектора (демон / Android):
 * сервер в LAN, обнаружение пиров, сопряжение по ссылке, обход известных пиров и relay.
 */
class SyncCoordinator(
    private val graph: AppGraph,
    private val localAddress: () -> String?,
    private val port: Int = Announcement.DEFAULT_SYNC_PORT,
) {
    private val client = LanSyncClient(LanSyncClient.httpClient())
    private val mutex = Mutex()
    private var offer: PairingOffer? = null
    private var server: LanSyncServer? = null
    var lastMessage: String = ""
        private set

    suspend fun startServer() {
        if (server != null) return
        val s = LanSyncServer(
            sessionFactory = graph::syncSession,
            secretFor = ::secretFor,
            onSynced = { report, address -> remember(report, address) },
            onError = { lastMessage = "Входящая синхронизация: ${it.message}" },
        )
        if (s.start(port)) server = s
    }

    fun stopServer() { server?.stop(); server = null }

    /** Секрет известного пира или, для нового устройства, секрет показанной сейчас ссылки сопряжения. */
    private fun secretFor(deviceId: String): ByteArray? =
        graph.sql.query("SELECT shared_secret FROM sync_peer WHERE peer_device_id = ?", listOf(deviceId)) { it.bytes(0) }
            .firstOrNull() ?: offer?.secret

    /** Ссылка для показа пользователю. Живёт до следующего вызова или успешного сопряжения. */
    suspend fun createPairingLink(): String? {
        val host = localAddress() ?: return null
        startServer()
        if (server == null) error(lastMessage.ifBlank { "Сервер синхронизации не запустился" })
        return PairingOffer.create(graph.identity.deviceId, host, port).also { offer = it }.toUri()
    }

    suspend fun pairWith(uri: String): String {
        val o = PairingOffer.parse(uri) ?: error("Неверная ссылка сопряжения")
        val report = mutex.withLock { client.sync(o.host, o.port, graph.syncSession(), o.secret) }
        remember(report, o.host)
        return "Сопряжено с «${report.peer.displayName}»: отправлено ${report.sent}, получено ${report.received.applied}"
    }

    /**
     * Когда закончилась последняя попытка в этом процессе. Неудачная тоже считается, чтобы не стучаться без остановки,
     * а оборванная (приложение свернули, система остановила работу) — нет: её нужно повторить при первой возможности.
     */
    @Volatile
    private var attemptedAt = 0L

    /** Есть ли на этом устройстве изменения, ещё не отправленные на сервер. */
    fun hasUnsent(): Boolean = graph.relayConfig()?.let { RelaySync(graph.sql, graph.engine, graph.identity.deviceId, it).hasUnsent() } ?: false

    /**
     * Автоматическая синхронизация: молча пропускается, если она была меньше [maxAgeMs] назад или синхронизировать не с чем.
     * [pushNow] — не ждать, если есть что отправить.
     */
    suspend fun autoSync(maxAgeMs: Long, pushNow: Boolean = false) {
        val paired = graph.relayConfig() != null || graph.sql.query("SELECT 1 FROM sync_peer LIMIT 1") { 1 }.isNotEmpty()
        if (!paired) return
        val age = graph.clock.nowMs() - attemptedAt
        if (age in 0 until maxAgeMs && !(pushNow && hasUnsent())) return
        runCatching { syncAll() }.onFailure { if (it is CancellationException) throw it; Log.w("sync", "автосинхронизация не удалась", it) }
    }

    suspend fun syncAll(): String = mutex.withLock {
        Log.i("sync", "синхронизация…")
        val result = runCatching { exchange() }
        currentCoroutineContext().ensureActive() // runCatching внутри обмена глотает и отмену
        result.onSuccess { r -> r.lines().forEach { Log.add(if (it.startsWith("Ошибка")) LogLevel.WARN else LogLevel.INFO, "sync", it) } }
            .onFailure { Log.w("sync", "синхронизация упала", it) }
        attemptedAt = graph.clock.nowMs()
        result.getOrThrow()
    }

    private suspend fun exchange(): String {
        val lines = ArrayList<String>()
        var changed = false
        val peers = graph.sql.query("SELECT peer_device_id, display_name, shared_secret, last_address FROM sync_peer WHERE last_address IS NOT NULL") {
            Triple(it.string(1)!!, it.bytes(2)!!, it.string(3)!!)
        }
        for ((name, secret, address) in peers) {
            val (host, p) = address.substringBeforeLast(':') to (address.substringAfterLast(':').toIntOrNull() ?: port)
            lines += runCatching {
                val r = client.sync(host, p, graph.syncSession(), secret)
                remember(r, host)
                changed = true
                "$name — синхронизировано: отправлено ${r.sent}, получено ${r.received.applied}"
            }.getOrElse { Log.w("sync", "$name ($host:$p) недоступно", it); "Ошибка: $name недоступно (${it.message})" }
        }
        graph.relayConfig()?.let { cfg ->
            lines += runCatching {
                val r = RelaySync(graph.sql, graph.engine, graph.identity.deviceId, cfg).syncOnce(RelayHttpApi(graph.http, cfg.url))
                val failed = r.applied.failed
                if (r.pushed > 0 || r.pulledBlobs > 0) changed = true
                graph.settings[Settings.LAST_SYNC_AT] = graph.clock.nowMs().toString()
                when {
                    failed.isNotEmpty() -> "Ошибка: не удалось применить изменений — ${failed.size}. ${failed.first().take(200)}"
                    r.pushed == 0 && r.applied.applied == 0 -> "Всё синхронизировано, новых изменений нет"
                    else -> "Синхронизировано: отправлено с этого устройства ${r.pushed}, получено с других ${r.applied.applied}"
                }
            }.getOrElse { Log.w("sync", "сервер", it); "Ошибка: сервер — ${it.message}" }
            runCatching { graph.connections.sync() }
                .onSuccess { r ->
                    if (r.received.isNotEmpty()) lines += "Подключено с другого устройства: " + r.received.joinToString(", ")
                    if (r.removed.isNotEmpty()) lines += "Отключено на другом устройстве: " + r.removed.joinToString(", ")
                }
                .onFailure { Log.w("sync", "подключения", it); lines += "Ошибка: подключения — ${it.message}" }
        }
        if (changed) graph.engine.compact()
        return (if (lines.isEmpty()) "Ошибка: нет сопряжённых устройств — сначала сопрягите их по ссылке" else lines.joinToString("\n")).also { lastMessage = it }
    }

    /** Пир, найденный широковещательным анонсом: обновляем адрес, если он сопряжён. */
    fun onAnnouncement(a: Announcement, host: String) {
        graph.sql.execute("UPDATE sync_peer SET last_address = ? WHERE peer_device_id = ?", listOf("$host:${a.port}", a.deviceId))
    }

    private fun remember(report: SyncReport, host: String) {
        val p = report.peer
        val address = if (host.contains(':') && !host.contains('.')) null else "${host.substringBefore(':')}:$port"
        graph.sql.execute(
            "INSERT INTO sync_peer(peer_device_id, display_name, shared_secret, last_address, last_sync_at, via_relay) VALUES (?, ?, ?, ?, ?, 0) " +
                "ON CONFLICT(peer_device_id) DO UPDATE SET display_name = excluded.display_name, shared_secret = excluded.shared_secret, " +
                "last_address = COALESCE(excluded.last_address, sync_peer.last_address), last_sync_at = excluded.last_sync_at",
            listOf(p.deviceId, p.displayName, p.secret, address, graph.clock.nowMs()),
        )
        if (offer?.secret?.contentEquals(p.secret) == true) offer = null
        lastMessage = "Синхронизировано с «${p.displayName}»"
    }
}
