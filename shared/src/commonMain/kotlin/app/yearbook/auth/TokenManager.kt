package app.yearbook.auth

import app.yearbook.collector.AuthRequiredException
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.get
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sync.ByteReader
import app.yearbook.sync.ByteWriter
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.http.parameters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Хранилище секретов ОС: DPAPI (Windows), файл 0600 в каталоге данных (Linux), Android Keystore.
 * Реализации — в демоне и androidApp; shared видит только интерфейс.
 */
interface CredentialVault {
    fun load(key: String): ByteArray?
    fun save(key: String, value: ByteArray)
    fun delete(key: String)
}

/** Обмен кода на токены, обновление по refresh_token, хранение в [CredentialVault]. */
class TokenManager(
    private val http: HttpClient,
    private val vault: CredentialVault,
    private val provider: OAuthProvider,
    private val nowMs: () -> Long,
) {
    private val key = "oauth:${provider.name}"
    private val mutex = Mutex()

    fun hasTokens(): Boolean = vault.load(key) != null

    suspend fun exchange(code: String, pkce: PkcePair): Tokens {
        val tokens = request(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to provider.redirectUri,
            "code_verifier" to pkce.verifier,
        )
        store(tokens)
        return tokens
    }

    /** Действующий access token; обновляет заранее (за минуту до истечения). */
    suspend fun accessToken(): String = mutex.withLock {
        val t = read() ?: throw AuthRequiredException("${provider.name}: вход не выполнен")
        if (!t.isExpired(nowMs())) return t.accessToken
        val refresh = t.refreshToken ?: throw AuthRequiredException("${provider.name}: сессия истекла")
        val fresh = request("grant_type" to "refresh_token", "refresh_token" to refresh)
        // Spotify может не вернуть новый refresh_token — оставляем прежний.
        val merged = fresh.copy(refreshToken = fresh.refreshToken ?: refresh)
        store(merged)
        merged.accessToken
    }

    fun logout() = vault.delete(key)

    private suspend fun request(vararg form: Pair<String, String>): Tokens {
        val root = http.submitForm(
            url = provider.tokenUrl,
            formParameters = parameters {
                form.forEach { (k, v) -> append(k, v) }
                append("client_id", provider.clientId)
            },
        ).jsonOrThrow(provider.name)
        return Tokens(
            accessToken = root["access_token"].str ?: throw AuthRequiredException("${provider.name}: нет access_token"),
            refreshToken = root["refresh_token"].str,
            expiresAtMs = nowMs() + (root["expires_in"].long ?: 3600) * 1000,
        )
    }

    private fun store(t: Tokens) {
        vault.save(key, ByteWriter().apply { string(t.accessToken); string(t.refreshToken ?: ""); long64(t.expiresAtMs) }.toByteArray())
    }

    private fun read(): Tokens? = vault.load(key)?.let { bytes ->
        val r = ByteReader(bytes)
        Tokens(r.string(), r.string().ifEmpty { null }, r.long64())
    }
}
