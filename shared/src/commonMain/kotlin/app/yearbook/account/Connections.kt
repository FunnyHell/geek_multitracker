package app.yearbook.account

import app.yearbook.Settings
import app.yearbook.auth.CredentialVault
import app.yearbook.auth.TokenManager
import app.yearbook.collector.hoyo.HoyoLab
import app.yearbook.core.Crypto
import app.yearbook.core.SecureRandom
import app.yearbook.core.toHex
import app.yearbook.keys.ApiKey
import app.yearbook.net.get
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.RelayConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.concurrent.Volatile
import kotlin.io.encoding.Base64

/** Запись на сервере: номер версии и шифротекст (null — ещё ничего не сохраняли). */
class RemoteVault(val version: Long, val blob: String?)

/** Где лежит общая запись подключений. Реализация — [AccountService]. */
interface ConnectionStore {
    /** null — нет входа в аккаунт или сервер старой версии. */
    suspend fun loadVault(): RemoteVault?
    /** false — запись успело изменить другое устройство. */
    suspend fun saveVault(expected: Long, blob: String): Boolean
}

/** Что изменилось на этом устройстве ([received], [removed]) и что ушло на остальные ([sent]). */
class ConnectionsReport(val received: Set<String> = emptySet(), val removed: Set<String> = emptySet(), val sent: Set<String> = emptySet()) {
    val changedHere: Boolean get() = received.isNotEmpty() || removed.isNotEmpty()
}

/**
 * Подключения к сервисам (Steam, Spotify, MyAnimeList, HoYoLab, свои ключи API) — общие для устройств аккаунта.
 *
 * Хранятся на сервере одной записью, зашифрованной ключом из ключа синхронизации: серверу она не видна. В журнал
 * изменений (а значит, в базу и её резервные копии) ключи не попадают — локально остаются только отпечатки.
 *
 * Сведение — по каждому пункту: новее тот, у кого больше `at`. Удаление передаётся только явным [disconnect]: если
 * хранилище секретов не открылось, пропажу ключа нельзя принять за желание отключить сервис на всех устройствах.
 */
class ConnectionSync(
    private val store: ConnectionStore,
    private val config: () -> RelayConfig?,
    private val vault: CredentialVault,
    private val settings: Settings,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
    /** Действующий Client ID сервиса: вход работает только с тем, с которым получен. */
    private val clientId: (service: String) -> String?,
) {
    companion object {
        const val STEAM = "Steam"
        const val SPOTIFY = "Spotify"
        const val MAL = "MyAnimeList"
        private const val STATE = "conn.state:"
        private const val FORGET = "conn.forget:"

        /** Подпись для пользователя → пункты записи. */
        private val GROUPS: Map<String, List<Item>> = mapOf(
            STEAM to listOf(Item.Setting(Settings.STEAM_ID), Item.Secret(Settings.SECRET_STEAM_KEY), Item.Setting(Settings.DEADLOCK_ACCOUNT)),
            SPOTIFY to listOf(Item.Login(SPOTIFY, Settings.SPOTIFY_CLIENT_ID)),
            MAL to listOf(Item.Login(MAL, Settings.MAL_CLIENT_ID)),
            "HoYoLab" to listOf(Item.Secret(HoyoLab.LTOKEN), Item.Secret(HoyoLab.LTUID)),
            "TMDB" to listOf(Item.Secret(ApiKey.TMDB.vaultKey)),
            "RAWG" to listOf(Item.Secret(Settings.SECRET_RAWG)),
            "IGDB" to listOf(Item.Setting(Settings.IGDB_CLIENT_ID), Item.Secret(Settings.SECRET_IGDB)),
        )
    }

    private sealed class Item(val id: String) {
        class Setting(val key: String) : Item("setting:$key")
        class Secret(val key: String) : Item("secret:$key")
        class Login(val service: String, val clientIdKey: String) : Item("login:$service")
    }

    private class State(val at: Long, val print: String)
    private class Keys(config: RelayConfig) {
        val space = config.spaceId
        val seal = Crypto.hkdf(config.key, ByteArray(0), "yearbook-connections".encodeToByteArray(), 32)
        val print = Crypto.hkdf(config.key, ByteArray(0), "yearbook-connections-print".encodeToByteArray(), 32)
        val aad = "yearbook-connections:$space".encodeToByteArray()
    }

    private val mutex = Mutex()

    var enabled: Boolean
        get() = settings.flag(Settings.SYNC_CONNECTIONS, default = true)
        set(value) {
            settings[Settings.SYNC_CONNECTIONS] = value.toString()
            // При повторном включении устройство присоединяется заново и берёт то, что на сервере.
            if (!value) sql.execute("DELETE FROM local_state WHERE key LIKE 'conn.%'")
        }

    /** Подключения этого аккаунта действительно общие: есть вход и переключатель включён. */
    val active: Boolean get() = enabled && config() != null

    /** Набор подключений на этом устройстве изменился (например, пересобрать коллекторы). Вызывается после [sync]. */
    @Volatile
    var onChanged: () -> Unit = {}

    suspend fun sync(): ConnectionsReport = mutex.withLock { exchange() }.also { if (it.changedHere) onChanged() }

    private suspend fun exchange(): ConnectionsReport {
        if (!enabled) return ConnectionsReport()
        val keys = Keys(config() ?: return ConnectionsReport())
        val received = LinkedHashSet<String>()
        val removed = LinkedHashSet<String>()
        repeat(4) {
            val remote = store.loadVault() ?: return ConnectionsReport(received, removed)
            val known: JsonObject = remote.blob?.let { open(keys, it) } ?: JsonObject(emptyMap())
            val next = LinkedHashMap<String, JsonElement>(known) // пункты, которых эта версия не знает, остаются как есть
            val sent = LinkedHashSet<String>()
            val afterPush = ArrayList<() -> Unit>()

            for ((group, items) in GROUPS) for (item in items) {
                val entry = known[item.id]
                val remoteAt = entry["at"].long ?: 0L
                val remoteValue = entry["value"].str
                val mine = read(item)
                val print = mine?.let { print(keys, it) }
                val state = state(keys, item)
                val forget = local(forgetKey(keys.space, item)) != null

                fun accept(value: String) {
                    if (value != mine) {
                        write(item, value)
                        // Обновлённый вход подхватывается на ходу, о нём сообщать не нужно.
                        if (mine == null || item !is Item.Login) received += group
                    }
                    setState(keys, item, State(remoteAt, print(keys, value)))
                    setLocal(forgetKey(keys.space, item), null)
                }
                fun offer(value: String?, at: Long) {
                    next[item.id] = buildJsonObject { put("at", at); value?.let { put("value", it) } }
                    sent += group
                    afterPush += {
                        setState(keys, item, value?.let { State(at, print(keys, it)) })
                        setLocal(forgetKey(keys.space, item), null)
                    }
                }
                val later = maxOf(nowMs(), remoteAt + 1)

                when {
                    mine == null && forget -> if (remoteValue != null) offer(null, later) else { setState(keys, item, null); setLocal(forgetKey(keys.space, item), null) }
                    mine == null -> if (remoteValue != null) accept(remoteValue)
                    // Устройство только присоединилось: верим аккаунту, а чего там нет — добавляем.
                    state == null -> if (remoteValue != null && !forget) accept(remoteValue) else offer(mine, later)
                    state.print == print -> when {
                        remoteAt > state.at && remoteValue != null -> accept(remoteValue)
                        remoteAt > state.at -> { erase(item); setState(keys, item, null); removed += group }
                        remoteAt < state.at -> offer(mine, state.at) // сервер восстановили из старой копии
                    }
                    // Изменилось и здесь, и там. Вход обновляется сам, поэтому он не отменяет отключение, а из двух берём свежий.
                    remoteAt > state.at && item is Item.Login && remoteValue == null -> { erase(item); setState(keys, item, null); removed += group }
                    remoteAt > state.at && item is Item.Login && expiresAt(remoteValue!!) >= expiresAt(mine) -> accept(remoteValue)
                    else -> offer(mine, later)
                }
            }
            if (sent.isEmpty()) return ConnectionsReport(received, removed)
            if (store.saveVault(remote.version, seal(keys, JsonObject(next)))) {
                afterPush.forEach { it() }
                return ConnectionsReport(received, removed, sent)
            }
        }
        error("подключения одновременно меняет другое устройство, попробуйте ещё раз")
    }

    /** Отключить сервис здесь, а если подключения общие — и на остальных устройствах. */
    suspend fun disconnect(group: String) {
        val shared = active
        GROUPS.getValue(group).forEach { item ->
            if (shared && read(item) != null) markForgotten(item)
            erase(item)
        }
        if (shared) sync()
    }

    /** Пользователь удалил отдельный ключ (секрет или настройку): вызвать после удаления. */
    fun forgotten(key: String) {
        val item = GROUPS.values.flatten().firstOrNull { it.id == "secret:$key" || it.id == "setting:$key" } ?: return
        if (active) markForgotten(item)
    }

    private fun markForgotten(item: Item) { config()?.let { setLocal(forgetKey(it.spaceId, item), "1") } }
    private fun forgetKey(space: String, item: Item) = "$FORGET$space:${item.id}"

    fun shares(key: String): Boolean = GROUPS.values.flatten().any { it.id == "secret:$key" || it.id == "setting:$key" }

    // ---------- Чтение и запись на устройстве ----------

    private fun read(item: Item): String? = when (item) {
        is Item.Setting -> settings[item.key]?.ifBlank { null }
        is Item.Secret -> vault.load(item.key)?.decodeToString()?.ifBlank { null }
        is Item.Login -> vault.load(TokenManager.vaultKey(item.service))?.let { tokens ->
            clientId(item.service)?.let { id -> buildJsonObject { put("clientId", id); put("tokens", Base64.encode(tokens)) }.toString() }
        }
    }

    private fun write(item: Item, value: String) {
        when (item) {
            is Item.Setting -> settings[item.key] = value
            is Item.Secret -> save(item.key, value.encodeToByteArray())
            is Item.Login -> {
                val o = Json.parseToJsonElement(value)
                val id = o["clientId"].str ?: error("нет Client ID")
                save(TokenManager.vaultKey(item.service), Base64.decode(o["tokens"].str ?: error("нет входа")))
                if (clientId(item.service) != id) settings[item.clientIdKey] = id
            }
        }
    }

    /** Запись в хранилище ОС может не удаться молча (демон закрыт), поэтому проверяем. */
    private fun save(key: String, value: ByteArray) {
        vault.save(key, value)
        check(vault.load(key)?.contentEquals(value) == true) { "хранилище секретов недоступно" }
    }

    private fun erase(item: Item) = when (item) {
        is Item.Setting -> settings[item.key] = null
        is Item.Secret -> vault.delete(item.key)
        is Item.Login -> vault.delete(TokenManager.vaultKey(item.service))
    }

    private fun expiresAt(login: String): Long =
        runCatching { TokenManager.decode(Base64.decode(Json.parseToJsonElement(login)["tokens"].str!!)).expiresAtMs }.getOrDefault(0L)

    // ---------- Шифрование и отметки ----------

    private fun print(keys: Keys, value: String) = Crypto.hmacSha256(keys.print, value.encodeToByteArray()).copyOf(16).toHex()

    private fun seal(keys: Keys, items: JsonObject): String {
        val nonce = SecureRandom.nextBytes(12)
        val plain = buildJsonObject { put("v", 1); put("items", items) }.toString().encodeToByteArray()
        return Base64.encode(nonce + Crypto.seal(keys.seal, nonce, plain, keys.aad))
    }

    private fun open(keys: Keys, blob: String): JsonObject {
        val raw = runCatching { Base64.decode(blob) }.getOrNull()?.takeIf { it.size > 28 }
        val plain = raw?.let { Crypto.open(keys.seal, it.copyOf(12), it.copyOfRange(12, it.size), keys.aad) }
            ?: error("запись подключений не расшифровалась") // чужую или испорченную запись не перезаписываем
        return Json.parseToJsonElement(plain.decodeToString())["items"] as? JsonObject ?: JsonObject(emptyMap())
    }

    private fun state(keys: Keys, item: Item): State? = local("$STATE${keys.space}:${item.id}")?.split('|')?.let { (at, print) -> State(at.toLong(), print) }
    private fun setState(keys: Keys, item: Item, s: State?) = setLocal("$STATE${keys.space}:${item.id}", s?.let { "${it.at}|${it.print}" })

    private fun local(key: String): String? = sql.queryOne("SELECT value FROM local_state WHERE key = ?", listOf(key)) { it.string(0) }
    private fun setLocal(key: String, value: String?) {
        if (value == null) sql.execute("DELETE FROM local_state WHERE key = ?", listOf(key))
        else sql.execute("INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", listOf(key, value))
    }
}
