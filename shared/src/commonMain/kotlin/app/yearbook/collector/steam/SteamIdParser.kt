package app.yearbook.collector.steam

/** Достаёт SteamID64 из того, что удобно вставить пользователю, и из локальной установки Steam. */
object SteamIdParser {
    private val id64 = Regex("""(?<!\d)(7656119\d{10})(?!\d)""")
    private val vanity = Regex("""steamcommunity\.com/id/([A-Za-z0-9_-]{2,32})""")

    /** SteamID64 из числа или ссылки `steamcommunity.com/profiles/7656…`; null — если его там нет. */
    fun fromText(text: String): String? = id64.find(text.trim())?.groupValues?.get(1)

    /** Имя из ссылки `steamcommunity.com/id/<имя>` — его превращает в SteamID64 Web API (ResolveVanityURL). */
    fun vanityName(text: String): String? = vanity.find(text)?.groupValues?.get(1)

    /**
     * `config/loginusers.vdf` локального Steam: аккаунты, входившие на этом ПК.
     * Предпочитаем помеченный `MostRecent "1"`, иначе первый.
     */
    fun fromLoginUsers(vdf: String): String? {
        val blocks = Regex(""""(7656119\d{10})"\s*\{([^}]*)\}""").findAll(vdf).map { it.groupValues[1] to it.groupValues[2] }.toList()
        val recent = blocks.firstOrNull { (_, body) -> Regex(""""MostRecent"\s*"1"""", RegexOption.IGNORE_CASE).containsMatchIn(body) }
        return (recent ?: blocks.firstOrNull())?.first
    }
}
