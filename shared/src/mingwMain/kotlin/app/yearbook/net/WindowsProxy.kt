package app.yearbook.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineBase
import io.ktor.client.engine.HttpClientEngineCapability
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.ProxyBuilder
import io.ktor.client.engine.http
import io.ktor.client.engine.winhttp.WinHttp
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpMethod
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.aSocket
import io.ktor.utils.io.InternalAPI
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UShortVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import platform.posix.getenv
import platform.windows.DWORDVar
import platform.windows.HKEY_CURRENT_USER
import platform.windows.RRF_RT_REG_DWORD
import platform.windows.RRF_RT_REG_SZ
import platform.windows.RegGetValueW
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Прокси Windows (его выставляют v2rayN, Clash и т. п.): сама WinHTTP его не берёт. */
@OptIn(ExperimentalForeignApi::class)
object WindowsProxy {
    private const val KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings"

    /** Подключить к [Http.client]: вызвать до создания первого клиента. */
    fun install() { Http.engineFactory = { ProxyRoutingEngine(::current) } }

    fun current(): String? =
        ProxyRules.parse(listOf("HTTPS_PROXY", "HTTP_PROXY").firstNotNullOfOrNull { getenv(it)?.toKString()?.ifBlank { null } } ?: fromRegistry())

    private fun fromRegistry(): String? = memScoped {
        val enabled = alloc<DWORDVar>()
        val size = alloc<DWORDVar>().apply { value = 4u }
        if (RegGetValueW(HKEY_CURRENT_USER, KEY, "ProxyEnable", RRF_RT_REG_DWORD.convert(), null, enabled.ptr, size.ptr) != 0 || enabled.value == 0u) return null
        val chars = 1024
        val buf = allocArray<UShortVar>(chars)
        size.value = (chars * 2).convert()
        if (RegGetValueW(HKEY_CURRENT_USER, KEY, "ProxyServer", RRF_RT_REG_SZ.convert(), null, buf, size.ptr) != 0) null else buf.toKString()
    }
}

/** Выбирает путь для каждого запроса по [ProxyRules]: на каждый прокси — свой движок WinHTTP. */
@OptIn(InternalAPI::class)
internal class ProxyRoutingEngine(private val proxy: () -> String?) : HttpClientEngineBase("yearbook-winhttp") {
    override val config = HttpClientEngineConfig()
    override val supportedCapabilities: Set<HttpClientEngineCapability<*>> = setOf(HttpTimeoutCapability)

    private val mutex = Mutex()
    private val engines = HashMap<String?, HttpClientEngine>()

    private suspend fun engine(via: String?): HttpClientEngine = mutex.withLock {
        engines.getOrPut(via) { WinHttp.create { proxy = via?.let { ProxyBuilder.http("http://$it") } } }
    }

    private var checked: Triple<String, Boolean, TimeMark>? = null

    /** VPN-клиент закрыт, а прокси в настройках остался: WinHTTP стучалась бы в него до таймаута запроса. */
    private suspend fun isAlive(address: String): Boolean {
        checked?.takeIf { it.first == address && it.third.elapsedNow() < 10.seconds }?.let { return it.second }
        val alive = withTimeoutOrNull(1_500) {
            runCatching {
                SelectorManager(Dispatchers.IO).use { selector ->
                    aSocket(selector).tcp().connect(address.substringBeforeLast(':'), address.substringAfterLast(':').toInt()).close()
                }
            }.isSuccess
        } ?: false
        checked = Triple(address, alive, TimeSource.Monotonic.markNow())
        return alive
    }

    override suspend fun execute(data: HttpRequestData): HttpResponseData {
        val host = data.url.host
        val routes = ProxyRules.routes(host, if (ProxyRules.isLocal(host)) null else proxy()?.takeIf { isAlive(it) })
        for (via in routes.dropLast(1)) {
            try {
                return engine(via).execute(data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!canRetry(e, data.method)) throw e
            }
        }
        return engine(routes.last()).execute(data)
    }

    /** Запрос с изменениями повторяем, только если он точно не ушёл: 12029 — нет соединения, 12007 — имя не нашлось. */
    private fun canRetry(e: Exception, method: HttpMethod) =
        method == HttpMethod.Get || e.message.orEmpty().let { "12029" in it || "12007" in it }

    override fun close() {
        super.close()
        engines.values.forEach { it.close() }
    }
}
