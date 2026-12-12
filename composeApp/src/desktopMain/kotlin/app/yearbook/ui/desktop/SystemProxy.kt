package app.yearbook.ui.desktop

import app.yearbook.net.ProxyRules
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Системный прокси для всех HTTP-запросов окна (Java сама его не берёт). Источники по порядку: переменные
 * HTTPS_PROXY/HTTP_PROXY, затем прокси Windows (Internet Settings, его выставляют v2rayN, Clash и т. п.).
 * Каким путём идти к хосту, решает [ProxyRules] — те же правила у демона.
 */
object SystemProxy {
    private const val TTL_MS = 15_000L
    private var checkedAt = 0L
    private var cached: String? = null

    fun install() {
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> {
                if (ProxyRules.isLocal(uri.host)) return listOf(Proxy.NO_PROXY)
                return ProxyRules.routes(uri.host, current()).map { via ->
                    if (via == null) Proxy.NO_PROXY
                    else Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(via.substringBeforeLast(':'), via.substringAfterLast(':').toInt()))
                }
            }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
    }

    /** VPN-клиент могут включить уже после запуска окна, поэтому настройка перечитывается. */
    @Synchronized
    private fun current(): String? {
        val now = System.currentTimeMillis()
        if (now - checkedAt > TTL_MS) { cached = ProxyRules.parse(fromEnv() ?: fromWindows()); checkedAt = now }
        return cached
    }

    private fun fromEnv(): String? =
        listOf("HTTPS_PROXY", "https_proxy", "HTTP_PROXY", "http_proxy").firstNotNullOfOrNull { System.getenv(it)?.ifBlank { null } }

    private fun fromWindows(): String? {
        if (!System.getProperty("os.name").lowercase().contains("win")) return null
        fun reg(name: String): String? = runCatching {
            val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", name)
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out.lines().firstOrNull { it.trim().startsWith(name) }?.trim()?.split(Regex("\\s+"), limit = 3)?.getOrNull(2)
        }.getOrNull()
        return if (reg("ProxyEnable") == "0x1") reg("ProxyServer") else null
    }
}
