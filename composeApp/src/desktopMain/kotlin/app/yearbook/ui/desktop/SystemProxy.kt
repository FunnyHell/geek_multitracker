package app.yearbook.ui.desktop

import app.yearbook.net.Http
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI

/**
 * Системный прокси для всех HTTP-запросов UI (Java сама его не берёт). Источники по порядку:
 * переменные HTTPS_PROXY/HTTP_PROXY, затем прокси Windows (Internet Settings, его выставляют v2rayN, Clash и т. п.).
 * Локальные адреса (демон на 127.0.0.1, LAN) всегда идут напрямую, сервер аккаунта — сначала напрямую, затем через прокси.
 */
object SystemProxy {
    fun install() {
        val proxy = fromEnv() ?: fromWindows() ?: return
        val direct = listOf(Proxy.NO_PROXY)
        val via = listOf(Proxy(Proxy.Type.HTTP, proxy))
        ProxySelector.setDefault(object : ProxySelector() {
            override fun select(uri: URI): List<Proxy> = when {
                isLocal(uri.host) -> direct
                uri.host != null && uri.host.equals(Http.ownServerHost, ignoreCase = true) -> direct + via
                else -> via
            }
            override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
        })
    }

    private fun isLocal(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']') ?: return true
        return h == "localhost" || h == "::1" || h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.") ||
            h.endsWith(".local") || Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(h)
    }

    private fun parse(s: String?): InetSocketAddress? {
        val v = s?.trim()?.substringAfter("://")?.substringAfterLast('@')?.trimEnd('/')?.ifBlank { null } ?: return null
        val host = v.substringBeforeLast(':')
        val port = v.substringAfterLast(':', "").toIntOrNull() ?: return null
        return InetSocketAddress.createUnresolved(host, port)
    }

    private fun fromEnv(): InetSocketAddress? =
        parse(System.getenv("HTTPS_PROXY") ?: System.getenv("https_proxy") ?: System.getenv("HTTP_PROXY") ?: System.getenv("http_proxy"))

    private fun fromWindows(): InetSocketAddress? {
        if (!System.getProperty("os.name").lowercase().contains("win")) return null
        fun reg(name: String): String? = runCatching {
            val p = ProcessBuilder("reg", "query", "HKCU\\Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings", "/v", name)
                .redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out.lines().firstOrNull { it.trim().startsWith(name) }?.trim()?.split(Regex("\\s+"), limit = 3)?.getOrNull(2)
        }.getOrNull()
        if (reg("ProxyEnable")?.let { it == "0x1" } != true) return null
        // «host:port» или «http=host:port;https=host:port»
        val server = reg("ProxyServer") ?: return null
        val entry = server.split(';').let { parts -> parts.firstOrNull { it.startsWith("https=") } ?: parts.firstOrNull { it.startsWith("http=") } ?: parts.first() }
        return parse(entry.substringAfter('='))
    }
}
