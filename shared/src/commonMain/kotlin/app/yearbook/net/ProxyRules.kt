package app.yearbook.net

/**
 * Каким путём идти к хосту, если в системе включён прокси. Общие правила окна (OkHttp) и демона (WinHTTP).
 * Прокси читается заново при каждом обращении: VPN-клиент могут включить и выключить, пока приложение работает.
 */
object ProxyRules {
    /** Пути по порядку: «host:port» прокси или null — напрямую. Следующий — если соединиться не удалось. */
    fun routes(host: String?, proxy: String?, ownServer: String? = Http.ownServerHost): List<String?> = when {
        proxy == null || isLocal(host) -> listOf(null)
        host.equals(ownServer, ignoreCase = true) -> listOf(null, proxy)
        else -> listOf(proxy, null) // прокси в настройках остался, а VPN-клиент закрыт — работаем напрямую
    }

    fun isLocal(host: String?): Boolean {
        val h = host?.lowercase()?.trim('[', ']')?.ifEmpty { null } ?: return true
        return h == "localhost" || h == "::1" || h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.") ||
            h.endsWith(".local") || Regex("""^172\.(1[6-9]|2\d|3[01])\.""").containsMatchIn(h)
    }

    /** Значение переменной окружения или ProxyServer из настроек Windows: «host:port», «http://host:port», «http=…;https=…». */
    fun parse(value: String?): String? {
        val parts = value?.split(';')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val entry = parts.firstOrNull { it.startsWith("https=") } ?: parts.firstOrNull { it.startsWith("http=") }
            ?: parts.firstOrNull { '=' !in it } ?: return null // «socks=…» не поддерживаем
        val v = entry.substringAfter('=').substringAfter("://").substringAfterLast('@').trimEnd('/')
        val port = v.substringAfterLast(':', "").toIntOrNull() ?: return null
        return v.substringBeforeLast(':').ifEmpty { null }?.let { "$it:$port" }
    }
}
