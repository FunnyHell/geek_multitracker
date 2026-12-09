package app.yearbook.keys

import app.yearbook.BuiltInKeys
import app.yearbook.Settings
import app.yearbook.auth.CredentialVault

/** Внешние API, которым нужен ключ. */
enum class ApiKey(val vaultKey: String) {
    TMDB("tmdb.apiKey"),
    RAWG(Settings.SECRET_RAWG),
    STEAM(Settings.SECRET_STEAM_KEY),
}

/**
 * Откуда брать ключ API, по порядку: свой ключ пользователя (CredentialVault) → вшитый при сборке (BuiltInKeys)
 * → сервер (позже: GET /keys или прокси /proxy/<service>, тогда ключ вообще не попадает на устройство).
 * Все места, где нужен ключ, должны идти через этот класс — так переезд на сервер затронет только его.
 */
class KeyProvider(private val vault: CredentialVault, private val server: (ApiKey) -> String? = { null }) {

    fun user(key: ApiKey): String? = vault.load(key.vaultKey)?.decodeToString()?.trim()?.ifBlank { null }

    fun builtIn(key: ApiKey): String? = when (key) {
        ApiKey.TMDB -> BuiltInKeys.tmdbApiKey
        ApiKey.RAWG -> BuiltInKeys.rawgApiKey
        ApiKey.STEAM -> null // ключ Steam привязан к аккаунту, общий не вшиваем
    }

    operator fun get(key: ApiKey): String? = user(key) ?: builtIn(key) ?: server(key)

    /** Откуда сейчас взят ключ — для подписи в настройках. */
    fun source(key: ApiKey): String? = when {
        user(key) != null -> "свой ключ"
        builtIn(key) != null -> "встроенный ключ"
        server(key) != null -> "сервер"
        else -> null
    }
}
