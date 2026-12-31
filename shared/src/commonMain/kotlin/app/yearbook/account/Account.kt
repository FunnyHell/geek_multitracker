package app.yearbook.account

import app.yearbook.log.Log
import app.yearbook.Settings
import app.yearbook.auth.CredentialVault
import app.yearbook.core.Crypto
import app.yearbook.core.SecureRandom
import app.yearbook.net.Http
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sync.RelayConfig
import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

data class ServerDevice(val deviceId: String, val name: String, val platform: String, val createdAt: Long, val lastSeenAt: Long, val replacedBy: String?)

/**
 * Аккаунт на нашем сервере (ник + пароль). Пароль не покидает устройство: из него PBKDF2 выводит секрет,
 * а из секрета HKDF — `auth` (уходит на сервер, тот хранит Argon2id-хэш) и `enc` (шифрует ключ синхронизации).
 * На сервере лежит только зашифрованный ключ — данные синхронизации остаются сквозь-зашифрованными.
 * Синхронизация идёт через уже существующий relay-механизм (RelayConfig) на том же сервере.
 */
class AccountService(
    private val http: HttpClient,
    private val settings: Settings,
    private val vault: CredentialVault,
    private val deviceId: () -> String,
) : ConnectionStore {
    companion object {
        const val SERVER = "account.server"
        const val NICK = "account.nick"
        const val TOKEN = "account.token"
        const val BOUND = "account.bound"
        /** Ключи API, выданные сервером: account.key.<имя>. */
        const val KEY_PREFIX = "account.key."
        private const val ITERATIONS = 100_000
    }

    val server: String? get() = settings[SERVER]
    val nick: String? get() = settings[NICK]
    val loggedIn: Boolean get() = token() != null && server != null
    /** Устройство уже привязано (выбран вариант «новое» или «заменяет»). */
    val deviceBound: Boolean get() = settings[BOUND] == deviceId()

    private fun token() = vault.load(TOKEN)?.decodeToString()

    private class Keys(val auth: ByteArray, val enc: ByteArray)

    private fun derive(nick: String, password: String): Keys {
        val master = Crypto.pbkdf2(password.encodeToByteArray(), "yearbook-account:${nick.trim().lowercase()}".encodeToByteArray(), ITERATIONS)
        return Keys(
            Crypto.hkdf(master, ByteArray(0), "yearbook-auth".encodeToByteArray(), 32),
            Crypto.hkdf(master, ByteArray(0), "yearbook-enc".encodeToByteArray(), 32),
        )
    }

    private fun wrap(enc: ByteArray, key: ByteArray): String {
        val nonce = SecureRandom.nextBytes(12)
        return Base64.encode(nonce + Crypto.seal(enc, nonce, key, "yearbook-space-key".encodeToByteArray()))
    }

    private fun unwrap(enc: ByteArray, blob: String): ByteArray? {
        val raw = runCatching { Base64.decode(blob) }.getOrNull() ?: return null
        if (raw.size < 12) return null
        return Crypto.open(enc, raw.copyOfRange(0, 12), raw.copyOfRange(12, raw.size), "yearbook-space-key".encodeToByteArray())
    }

    init { rememberHost(server) }

    private fun normalize(url: String) = url.trim().trimEnd('/').let { if (it.startsWith("http")) it else "https://$it" }.also(::rememberHost)

    private fun rememberHost(url: String?) { Http.ownServerHost = url?.let { runCatching { Url(it).host }.getOrNull() } }

    /** Вход и регистрация: вместо технического текста — что именно проверить. */
    private suspend fun <T> reach(url: String, block: suspend () -> T): T = try {
        block()
    } catch (e: IOException) {
        error("сервер $url не отвечает. Проверьте адрес и порт; если они верны, порт на сервере закрыт или сервер выключен (${e.message})")
    }

    /** Ответ входа и регистрации: на чужом порту может отвечать роутер или другой сайт. */
    private fun parseAuth(url: String, body: String) =
        runCatching { Json.parseToJsonElement(body) }.getOrNull()?.takeIf { it["token"].str != null }
            ?: error("по адресу $url отвечает не сервер Yearbook")

    private suspend fun check(r: HttpResponse): String {
        val body = r.bodyAsText()
        // Пустой 401 — токен не принят (истёк или вход отменён); у неверного пароля текст свой.
        if (r.status == HttpStatusCode.Unauthorized && body.isBlank()) error("вход на сервере больше не действует, войдите в аккаунт заново")
        if (!r.status.isSuccess()) error(body.takeIf { it.isNotBlank() && it.length < 200 && !it.trimStart().startsWith("<") } ?: "сервер ответил ${r.status.value}")
        return body
    }

    private suspend fun postJson(url: String, body: String, auth: Boolean = false) = http.post(url) {
        contentType(ContentType.Application.Json)
        if (auth) token()?.let { header("Authorization", "Bearer $it") }
        setBody(body)
    }

    /**
     * Регистрация. Ключ синхронизации берётся текущий (если relay уже был настроен) или создаётся новый,
     * шифруется и уходит на сервер — с ним другие устройства после входа получат доступ к данным.
     */
    suspend fun register(serverUrl: String, nick: String, password: String) {
        val url = normalize(serverUrl)
        val keys = derive(nick, password)
        val existing = settings[Settings.RELAY_URI]?.let(RelayConfig::parse)
        val relay = RelayConfig(url, existing?.key ?: SecureRandom.nextBytes(32))
        val body = buildJsonObject {
            put("nick", nick.trim()); put("auth", Base64.encode(keys.auth)); put("keyBlob", wrap(keys.enc, relay.key))
        }
        Log.i("account", "регистрация на ${url.substringAfter("://")}")
        val r = parseAuth(url, reach(url) { check(postJson("$url/v1/auth/register", body.toString())) })
        Log.i("account", "регистрация прошла")
        save(url, nick.trim(), r["token"].str ?: error("нет токена"), relay)
    }

    suspend fun login(serverUrl: String, nick: String, password: String) {
        val url = normalize(serverUrl)
        val keys = derive(nick, password)
        val body = buildJsonObject { put("nick", nick.trim()); put("auth", Base64.encode(keys.auth)) }
        Log.i("account", "вход на ${url.substringAfter("://")}")
        val r = parseAuth(url, reach(url) { check(postJson("$url/v1/auth/login", body.toString())) })
        Log.i("account", "вход выполнен" + if (r["keyBlob"].str == null) ", ключа синхронизации на сервере нет" else "")
        val token = r["token"].str ?: error("нет токена")
        val blob = r["keyBlob"].str
        val key = blob?.let { unwrap(keys.enc, it) ?: error("не удалось расшифровать ключ синхронизации") }
        val relay = RelayConfig(url, key ?: SecureRandom.nextBytes(32))
        save(url, nick.trim(), token, relay)
        // Аккаунт создан без ключа (старый клиент) — выкладываем свой.
        if (key == null) putJson("$url/v1/account/key", buildJsonObject { put("keyBlob", wrap(keys.enc, relay.key)) }.toString())
    }

    private suspend fun putJson(url: String, json: String) = check(
        http.put(url) {
            contentType(ContentType.Application.Json)
            token()?.let { header("Authorization", "Bearer $it") }
            setBody(json)
        },
    )

    private fun save(url: String, nick: String, token: String, relay: RelayConfig) {
        settings[SERVER] = url
        settings[NICK] = nick
        vault.save(TOKEN, token.encodeToByteArray())
        settings[Settings.RELAY_URI] = relay.toUri()
        settings[BOUND] = null
    }

    /** Привязать это устройство: новое или вместо [replaces] (например, после переустановки ОС). */
    suspend fun bindDevice(name: String, platform: String, replaces: String?) {
        val url = server ?: error("не выполнен вход")
        val body = buildJsonObject {
            put("deviceId", deviceId()); put("name", name); put("platform", platform)
            replaces?.let { put("replaces", it) }
        }
        check(postJson("$url/v1/devices", body.toString(), auth = true))
        settings[BOUND] = deviceId()
        refreshKeys()
    }

    suspend fun devices(): List<ServerDevice> {
        val url = server ?: return emptyList()
        val body = check(http.get("$url/v1/devices") { token()?.let { header("Authorization", "Bearer $it") } })
        return Json.parseToJsonElement(body).list.map {
            ServerDevice(
                it["deviceId"].str.orEmpty(), it["name"].str.orEmpty(), it["platform"].str.orEmpty(),
                it["createdAt"].long ?: 0, it["lastSeenAt"].long ?: 0, it["replacedBy"].str,
            )
        }
    }

    /** Ключи API с сервера (TMDB, RAWG…) — сохраняются локально, KeyProvider берёт их последними. */
    suspend fun refreshKeys() {
        val url = server ?: return
        val body = runCatching { check(http.get("$url/v1/keys") { token()?.let { header("Authorization", "Bearer $it") } }) }.getOrNull() ?: return
        val obj = Json.parseToJsonElement(body)
        listOf("tmdb", "rawg", "spotify", "mal").forEach { k -> settings[KEY_PREFIX + k] = (obj[k] as? JsonPrimitive)?.content }
    }

    fun serverKey(name: String): String? = settings[KEY_PREFIX + name]

    override suspend fun loadVault(): RemoteVault? {
        val url = server ?: return null
        val token = token() ?: return null
        val r = http.get("$url/v1/account/vault") { header("Authorization", "Bearer $token") }
        if (r.status == HttpStatusCode.NotFound) return null // сервер ещё не обновился
        val o = Json.parseToJsonElement(check(r))
        return RemoteVault(o["version"].long ?: 0, o["blob"].str)
    }

    override suspend fun saveVault(expected: Long, blob: String): Boolean {
        val url = server ?: error("не выполнен вход")
        val r = http.put("$url/v1/account/vault") {
            contentType(ContentType.Application.Json)
            token()?.let { header("Authorization", "Bearer $it") }
            setBody(buildJsonObject { put("expected", expected); put("blob", blob) }.toString())
        }
        if (r.status == HttpStatusCode.Conflict) return false
        check(r)
        return true
    }

    /** Запрос к своему серверу от имени вошедшего пользователя (друзья, профиль). Ошибка — текст ответа сервера. */
    suspend fun authed(method: HttpMethod, path: String, body: String? = null): String {
        val url = server ?: error("Войдите в аккаунт в профиле")
        return check(
            http.request(url + path) {
                this.method = method
                token()?.let { header("Authorization", "Bearer $it") }
                if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
            },
        )
    }

    suspend fun logout() {
        Log.i("account", "выход из аккаунта")
        server?.let { url -> runCatching { http.delete("$url/v1/auth/session") { token()?.let { header("Authorization", "Bearer $it") } } } }
        vault.delete(TOKEN)
        listOf(SERVER, NICK, BOUND, KEY_PREFIX + "tmdb", KEY_PREFIX + "rawg").forEach { settings[it] = null }
        // Ключ синхронизации оставляем: данные на этом устройстве и так есть, а relay без входа не нужен.
        settings[Settings.RELAY_URI] = null
    }
}
