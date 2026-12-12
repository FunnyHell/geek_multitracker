package app.yearbook.auth

import app.yearbook.collector.AuthRequiredException
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.HttpStatusException
import app.yearbook.net.get
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sync.ByteReader
import app.yearbook.sync.ByteWriter
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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
    /** Свериться с другими устройствами: вход общий, а refresh_token у Spotify одноразовый. */
    private val syncLogins: (suspend () -> Unit)? = null,
) {
    companion object {
        fun vaultKey(provider: String) = "oauth:$provider"

        fun decode(bytes: ByteArray): Tokens {
            val r = ByteReader(bytes)
            return Tokens(r.string(), r.string().ifEmpty { null }, r.long64())
        }
    }

    private val key = vaultKey(provider.name)
    private val mutex = Mutex()

    fun hasTokens(): Boolean = vault.load(key) != null

    suspend fun exchange(code: String, pkce: PkcePair): Tokens {
        val tokens = request(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to provider.redirectUri,
            "code_verifier" to pkce.verifier,
        )
        shareLogins()
        store(tokens)
        shareLogins()
        return tokens
    }

    /** Действующий access token; обновляет заранее (за минуту до истечения). */
    suspend fun accessToken(): String = mutex.withLock {
        var t = read() ?: throw AuthRequiredException("${provider.name}: вход не выполнен")
        if (!t.isExpired(nowMs())) return t.accessToken
        // Вход мог уже обновить другое устройство — или сервис отключили.
        shareLogins()
        t = read() ?: throw AuthRequiredException("${provider.name}: вход не выполнен")
        if (!t.isExpired(nowMs())) return t.accessToken
        val fresh = try {
            refresh(t)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Другое устройство обновило вход одновременно с нами: наш refresh_token уже недействителен, берём его.
            shareLogins()
            val newer = read()?.takeIf { it.refreshToken != t.refreshToken } ?: throw e
            if (newer.isExpired(nowMs())) refresh(newer) else return newer.accessToken
        }
        store(fresh)
        shareLogins()
        fresh.accessToken
    }

    private suspend fun refresh(t: Tokens): Tokens {
        val refresh = t.refreshToken ?: throw AuthRequiredException("${provider.name}: сессия истекла")
        val fresh = try {
            request("grant_type" to "refresh_token", "refresh_token" to refresh)
        } catch (e: HttpStatusException) {
            // 400 invalid_grant: доступ отозван или refresh_token устарел.
            if (e.status == 400) throw AuthRequiredException("вход в ${provider.name} устарел, войдите заново")
            throw e
        }
        // Spotify может не вернуть новый refresh_token — оставляем прежний.
        return fresh.copy(refreshToken = fresh.refreshToken ?: refresh)
    }

    /** Недоступный сервер не должен мешать работе с сервисом. */
    private suspend fun shareLogins() {
        val sync = syncLogins ?: return
        withTimeoutOrNull(8_000) {
            try { sync() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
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

    private fun read(): Tokens? = vault.load(key)?.let(::decode)
}
