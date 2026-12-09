package app.yearbook.sync.transport

import app.yearbook.sync.Announcement
import app.yearbook.sync.FrameChannel
import app.yearbook.sync.SyncReport
import app.yearbook.sync.SyncSession
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.BoundDatagramSocket
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.aSocket
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.core.buildPacket
import io.ktor.utils.io.core.writeFully
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readBytes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray
import kotlin.time.Duration.Companion.seconds

/** WebSocket-сессия Ktor как канал бинарных кадров протокола. */
class WebSocketFrameChannel(private val ws: DefaultWebSocketSession) : FrameChannel {
    override suspend fun send(frame: ByteArray) = ws.send(Frame.Binary(true, frame))

    override suspend fun receive(): ByteArray {
        while (true) {
            when (val f = ws.incoming.receive()) {
                is Frame.Binary -> return f.readBytes()
                is Frame.Close -> throw IllegalStateException("Соединение закрыто пиром")
                else -> Unit
            }
        }
    }
}

/**
 * Сервер синхронизации: на десктопе работает в демоне постоянно, на Android — пока открыто приложение
 * или выполняется SyncWorker. Секрет клиента ищется в sync_peer, для нового устройства — активный код сопряжения.
 */
class LanSyncServer(
    private val sessionFactory: () -> SyncSession,
    private val secretFor: (deviceId: String) -> ByteArray?,
    private val onSynced: (SyncReport, remoteAddress: String) -> Unit,
    private val onError: (Throwable) -> Unit,
) {
    private var server: EmbeddedServer<*, *>? = null

    /**
     * Запустить сервер. Если порт занят (например, запущен второй экземпляр), сервер не стартует —
     * ошибка уходит в [onError], а не роняет процесс: CIO привязывается к порту асинхронно,
     * и необработанное исключение в его корутине завершило бы весь демон.
     */
    suspend fun start(port: Int = Announcement.DEFAULT_SYNC_PORT): Boolean {
        val free = runCatching {
            val selector = SelectorManager(Dispatchers.IO)
            try { aSocket(selector).tcp().bind(InetSocketAddress("0.0.0.0", port)).close() } finally { selector.close() }
        }
        if (free.isFailure) {
            onError(IllegalStateException("порт $port занят — входящая синхронизация выключена"))
            return false
        }
        server = embeddedServer(CIO, port = port, host = "0.0.0.0") {
            install(WebSockets) {
                pingPeriodMillis = 15_000
                maxFrameSize = 16L * 1024 * 1024
            }
            routing {
                webSocket(PATH) {
                    try {
                        val report = sessionFactory().runServer(WebSocketFrameChannel(this), secretFor)
                        onSynced(report, call.request.local.remoteAddress)
                    } catch (e: Throwable) {
                        onError(e)
                    } finally {
                        close()
                    }
                }
            }
        }.start(wait = false)
        return true
    }

    fun stop() {
        server?.stop(gracePeriodMillis = 500, timeoutMillis = 2_000)
        server = null
    }

    companion object {
        const val PATH = "/yearbook/sync"
    }
}

class LanSyncClient(private val http: HttpClient) {
    suspend fun sync(host: String, port: Int, session: SyncSession, secret: ByteArray): SyncReport {
        var result: SyncReport? = null
        http.webSocket(host = host, port = port, path = LanSyncServer.PATH) {
            result = session.runClient(WebSocketFrameChannel(this), secret)
        }
        return result ?: error("Сессия синхронизации не завершилась")
    }

    companion object {
        fun httpClient(): HttpClient = HttpClient { install(ClientWebSockets) }
    }
}

/**
 * Обнаружение по UDP broadcast: раз в [periodSeconds] рассылаем анонс и слушаем чужие.
 * mDNS был бы стандартнее, но часто режется роутерами и на Android требует NsdManager;
 * broadcast в пределах сегмента работает везде одинаково.
 */
class LanDiscovery(
    private val self: Announcement,
    private val periodSeconds: Int = 30,
) {
    private val _found = MutableSharedFlow<Pair<Announcement, String>>(extraBufferCapacity = 16)
    val found: SharedFlow<Pair<Announcement, String>> = _found

    fun start(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) { runCatching { run() } }
    }

    private suspend fun run() = kotlinx.coroutines.coroutineScope {
        run {
            val selector = SelectorManager(Dispatchers.IO)
            val socket: BoundDatagramSocket = aSocket(selector).udp().bind(InetSocketAddress("0.0.0.0", Announcement.DISCOVERY_PORT)) {
                broadcast = true
                reuseAddress = true
            }
            launch {
                while (isActive) {
                    val d = socket.receive()
                    val a = Announcement.decode(d.packet.readByteArray()) ?: continue
                    if (a.deviceId == self.deviceId) continue
                    val host = (d.address as? InetSocketAddress)?.hostname ?: continue
                    _found.tryEmit(a to host)
                }
            }.invokeOnCompletion { }
            while (isActive) {
                val bytes = self.encode()
                socket.send(
                    Datagram(buildPacket { writeFully(bytes) }, InetSocketAddress("255.255.255.255", Announcement.DISCOVERY_PORT)),
                )
                delay(periodSeconds.seconds)
            }
        }
    }
}
