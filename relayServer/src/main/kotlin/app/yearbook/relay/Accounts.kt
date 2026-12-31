package app.yearbook.relay

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore

/**
 * Аккаунты: ник + пароль. Пароль на сервер не приходит — клиент выводит из него два ключа (PBKDF2 → HKDF):
 * `auth` (его сервер хэширует Argon2id и сверяет при входе) и `enc` (им клиент шифрует ключ синхронизации;
 * на сервере лежит только зашифрованный ключ). Поэтому сервер не может прочитать данные синхронизации.
 */
class AccountStore(
    file: File,
    /** Токен, которым не пользовались дольше этого, больше не принимается и удаляется при чистке. */
    private val sessionTtlMs: Long = SESSION_TTL_DAYS * 86_400_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val random = SecureRandom()
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use {
            it.execute("PRAGMA journal_mode = WAL")
            // В тот же файл пишет SocialStore своим соединением: без ожидания одновременная запись падала бы с SQLITE_BUSY.
            it.execute("PRAGMA busy_timeout = 5000")
            it.execute(
                """CREATE TABLE IF NOT EXISTS account (id INTEGER PRIMARY KEY AUTOINCREMENT, nick TEXT NOT NULL UNIQUE COLLATE NOCASE,
                   auth_hash BLOB NOT NULL, auth_salt BLOB NOT NULL, key_blob TEXT, created_at INTEGER NOT NULL)""",
            )
            it.execute(
                """CREATE TABLE IF NOT EXISTS session (token_hash BLOB PRIMARY KEY, account_id INTEGER NOT NULL, device_id TEXT,
                   created_at INTEGER NOT NULL, last_used_at INTEGER NOT NULL)""",
            )
            it.execute(
                """CREATE TABLE IF NOT EXISTS device (account_id INTEGER NOT NULL, device_id TEXT NOT NULL, name TEXT NOT NULL,
                   platform TEXT NOT NULL, created_at INTEGER NOT NULL, last_seen_at INTEGER NOT NULL, replaced_by TEXT,
                   PRIMARY KEY (account_id, device_id))""",
            )
            it.execute("CREATE TABLE IF NOT EXISTS account_vault (account_id INTEGER PRIMARY KEY, version INTEGER NOT NULL, blob TEXT NOT NULL)")
        }
    }

    /**
     * Argon2id — это 32 МБ и сотня миллисекунд на попытку. Считается вне блокировки хранилища (иначе поток входов
     * останавливал бы все запросы с токеном), но не больше [ARGON_PARALLEL] сразу: память под наплыв не растёт.
     */
    private val argonSlots = Semaphore(ARGON_PARALLEL, true)

    private fun argon(secret: ByteArray, salt: ByteArray): ByteArray {
        argonSlots.acquire()
        try { return argonUnlimited(secret, salt) } finally { argonSlots.release() }
    }

    private fun argonUnlimited(secret: ByteArray, salt: ByteArray): ByteArray {
        val gen = Argon2BytesGenerator()
        gen.init(
            Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withSalt(salt).withMemoryAsKB(32 * 1024)
                .withIterations(3).withParallelism(1).build(),
        )
        return ByteArray(32).also { gen.generateBytes(secret, it) }
    }

    private fun sha(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)

    private fun newToken(accountId: Long): String {
        val token = ByteArray(32).also(random::nextBytes)
        val t = now()
        conn.prepareStatement("INSERT INTO session(token_hash, account_id, created_at, last_used_at) VALUES (?, ?, ?, ?)").use {
            it.setBytes(1, sha(token)); it.setLong(2, accountId); it.setLong(3, t); it.setLong(4, t); it.executeUpdate()
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token)
    }

    @Synchronized
    private fun nickTaken(nick: String): Boolean =
        conn.prepareStatement("SELECT 1 FROM account WHERE nick = ?").use { it.setString(1, nick); it.executeQuery().use { r -> r.next() } }

    /** Токен нового аккаунта, либо null, если ник занят. Хэш считается до блокировки. */
    fun register(nick: String, auth: ByteArray, keyBlob: String?): String? {
        if (nickTaken(nick)) return null
        val salt = ByteArray(16).also(random::nextBytes)
        val hash = argon(auth, salt)
        return synchronized(this) {
            // Ник могли занять, пока считался хэш.
            if (nickTaken(nick)) return null
            conn.prepareStatement("INSERT INTO account(nick, auth_hash, auth_salt, key_blob, created_at) VALUES (?, ?, ?, ?, ?)").use {
                it.setString(1, nick); it.setBytes(2, hash); it.setBytes(3, salt); it.setString(4, keyBlob)
                it.setLong(5, System.currentTimeMillis()); it.executeUpdate()
            }
            val id = conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
            newToken(id)
        }
    }

    /** Токен и зашифрованный ключ синхронизации, либо null при неверных данных. */
    fun login(nick: String, auth: ByteArray): Pair<String, String?>? {
        val row = synchronized(this) {
            conn.prepareStatement("SELECT id, auth_hash, auth_salt, key_blob FROM account WHERE nick = ?").use {
                it.setString(1, nick)
                it.executeQuery().use { r -> if (r.next()) listOf(r.getLong(1), r.getBytes(2), r.getBytes(3), r.getString(4)) else null }
            }
        } ?: run { argon(auth, ByteArray(16)); return null } // одинаковое время ответа для несуществующего ника
        val ok = MessageDigest.isEqual(row[1] as ByteArray, argon(auth, row[2] as ByteArray))
        return if (ok) synchronized(this) { newToken(row[0] as Long) } to row[3] as String? else null
    }

    @Synchronized
    fun accountOf(token: String): Long? {
        val raw = runCatching { Base64.getUrlDecoder().decode(token) }.getOrNull() ?: return null
        val h = sha(raw)
        val t = now()
        val (id, lastUsed) = conn.prepareStatement("SELECT account_id, last_used_at FROM session WHERE token_hash = ?").use {
            it.setBytes(1, h); it.executeQuery().use { r -> if (r.next()) r.getLong(1) to r.getLong(2) else null }
        } ?: return null
        if (t - lastUsed > sessionTtlMs) return null
        // Отметка нужна только для срока жизни: писать её на каждый запрос незачем.
        if (t - lastUsed > TOUCH_EVERY_MS) {
            conn.prepareStatement("UPDATE session SET last_used_at = ? WHERE token_hash = ?").use { it.setLong(1, t); it.setBytes(2, h); it.executeUpdate() }
        }
        return id
    }

    /** Удаляет токены, которыми не пользовались дольше срока жизни. Сколько удалено. */
    @Synchronized
    fun pruneSessions(): Int =
        conn.prepareStatement("DELETE FROM session WHERE last_used_at < ?").use { it.setLong(1, now() - sessionTtlMs); it.executeUpdate() }

    @Synchronized
    fun logout(token: String) {
        val raw = runCatching { Base64.getUrlDecoder().decode(token) }.getOrNull() ?: return
        conn.prepareStatement("DELETE FROM session WHERE token_hash = ?").use { it.setBytes(1, sha(raw)); it.executeUpdate() }
    }

    @Synchronized
    fun setKeyBlob(account: Long, blob: String) =
        conn.prepareStatement("UPDATE account SET key_blob = ? WHERE id = ?").use { it.setString(1, blob); it.setLong(2, account); it.executeUpdate() }

    @Synchronized
    fun keyBlob(account: Long): String? =
        conn.prepareStatement("SELECT key_blob FROM account WHERE id = ?").use { it.setLong(1, account); it.executeQuery().use { r -> if (r.next()) r.getString(1) else null } }

    /** Подключения к сервисам, зашифрованные на устройстве: версия и шифротекст. Хранится только последняя запись. */
    @Synchronized
    fun vault(account: Long): Pair<Long, String>? =
        conn.prepareStatement("SELECT version, blob FROM account_vault WHERE account_id = ?").use {
            it.setLong(1, account); it.executeQuery().use { r -> if (r.next()) r.getLong(1) to r.getString(2) else null }
        }

    /** Новая версия, либо null, если запись с тех пор изменило другое устройство. */
    @Synchronized
    fun saveVault(account: Long, expected: Long, blob: String): Long? {
        if ((vault(account)?.first ?: 0L) != expected) return null
        conn.prepareStatement(
            "INSERT INTO account_vault(account_id, version, blob) VALUES (?, ?, ?) ON CONFLICT(account_id) DO UPDATE SET version = excluded.version, blob = excluded.blob",
        ).use { it.setLong(1, account); it.setLong(2, expected + 1); it.setString(3, blob); it.executeUpdate() }
        return expected + 1
    }

    /** Привязка устройства. [replaces] — устройство, которое оно заменяет (переустановка ОС): старое помечается. */
    @Synchronized
    fun bindDevice(account: Long, deviceId: String, name: String, platform: String, replaces: String?) {
        val now = System.currentTimeMillis()
        conn.prepareStatement(
            """INSERT INTO device(account_id, device_id, name, platform, created_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?)
               ON CONFLICT(account_id, device_id) DO UPDATE SET name = excluded.name, platform = excluded.platform, last_seen_at = excluded.last_seen_at, replaced_by = NULL""",
        ).use {
            it.setLong(1, account); it.setString(2, deviceId); it.setString(3, name); it.setString(4, platform)
            it.setLong(5, now); it.setLong(6, now); it.executeUpdate()
        }
        if (replaces != null && replaces != deviceId) {
            conn.prepareStatement("UPDATE device SET replaced_by = ? WHERE account_id = ? AND device_id = ?").use {
                it.setString(1, deviceId); it.setLong(2, account); it.setString(3, replaces); it.executeUpdate()
            }
        }
    }

    @Synchronized
    fun devices(account: Long): List<Map<String, Any?>> =
        conn.prepareStatement("SELECT device_id, name, platform, created_at, last_seen_at, replaced_by FROM device WHERE account_id = ? ORDER BY last_seen_at DESC").use {
            it.setLong(1, account)
            it.executeQuery().use { r ->
                buildList {
                    while (r.next()) add(
                        mapOf(
                            "deviceId" to r.getString(1), "name" to r.getString(2), "platform" to r.getString(3),
                            "createdAt" to r.getLong(4), "lastSeenAt" to r.getLong(5), "replacedBy" to r.getString(6),
                        ),
                    )
                }
            }
        }
}

/** Одновременных расчётов Argon2id на сервере. */
private const val ARGON_PARALLEL = 2

/** Срок жизни неиспользуемого токена по умолчанию. Активное устройство обращается к серверу каждые несколько минут. */
const val SESSION_TTL_DAYS = 90L

private const val TOUCH_EVERY_MS = 3_600_000L

/**
 * Ограничение попыток входа: не больше 10 неудач на ник за 15 минут. Перебор по разным никам оставлял бы
 * в памяти запись на каждый, поэтому устаревшие записи вычищаются, а число ников ограничено.
 */
internal object LoginLimiter {
    private const val WINDOW_MS = 15 * 60_000L
    private const val MAX_FAILS = 10
    private const val MAX_NICKS = 10_000
    private val fails = ConcurrentHashMap<String, MutableList<Long>>()

    fun blocked(nick: String, now: Long = System.currentTimeMillis()): Boolean {
        val l = fails[nick.lowercase()] ?: return false
        synchronized(l) { l.removeAll { now - it > WINDOW_MS }; return l.size >= MAX_FAILS }
    }

    fun fail(nick: String, now: Long = System.currentTimeMillis()) {
        if (fails.size >= MAX_NICKS) sweep(now)
        val l = fails.getOrPut(nick.lowercase()) { mutableListOf() }
        synchronized(l) { l += now }
    }

    private fun sweep(now: Long) {
        fails.entries.removeIf { (_, l) -> synchronized(l) { l.removeAll { now - it > WINDOW_MS }; l.isEmpty() } }
        // Всё ещё переполнено свежими неудачами — забываем часть: память важнее точности счётчика под атакой.
        if (fails.size >= MAX_NICKS) fails.keys.take(fails.size - MAX_NICKS / 2).forEach { fails.remove(it) }
    }

    internal val size: Int get() = fails.size
}

private val NICK = Regex("^[\\p{L}\\p{N}_.-]{2,32}$")

private suspend fun ApplicationCall.json(): JsonObject? = runCatching { Json.parseToJsonElement(receiveText()).jsonObject }.getOrNull()
private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.contentOrNull
private suspend fun ApplicationCall.ok(o: JsonObject) = respondText(o.toString(), ContentType.Application.Json)
private fun ApplicationCall.bearer() = request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()

/** API-ключи, которые сервер раздаёт вошедшим пользователям (переменные окружения). */
/** Общие ключи для вошедших: ключи каталогов и публичные Client ID (OAuth с PKCE, секрета у них нет). */
private val API_KEYS = mapOf(
    "tmdb" to System.getenv("TMDB_API_KEY"),
    "rawg" to System.getenv("RAWG_API_KEY"),
    "spotify" to System.getenv("SPOTIFY_CLIENT_ID"),
    "mal" to System.getenv("MAL_CLIENT_ID"),
).filterValues { !it.isNullOrBlank() }

fun Route.accounts(store: AccountStore, allowRegistration: Boolean) {
    suspend fun ApplicationCall.account(): Long? = bearer()?.let(store::accountOf) ?: run { respond(HttpStatusCode.Unauthorized); null }

    post("/v1/auth/register") {
        if (!allowRegistration) return@post call.respond(HttpStatusCode.Forbidden, "Регистрация закрыта")
        val b = call.json() ?: return@post call.respond(HttpStatusCode.BadRequest)
        val nick = b.s("nick")?.trim().orEmpty()
        val auth = b.s("auth")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        if (!NICK.matches(nick) || auth == null || auth.size != 32) return@post call.respond(HttpStatusCode.BadRequest, "Ник: 2–32 символа")
        val token = withContext(Dispatchers.IO) { store.register(nick, auth, b.s("keyBlob")) } ?: return@post call.respond(HttpStatusCode.Conflict, "Ник занят")
        call.ok(buildJsonObject { put("token", token) })
    }
    post("/v1/auth/login") {
        val b = call.json() ?: return@post call.respond(HttpStatusCode.BadRequest)
        val nick = b.s("nick")?.trim().orEmpty()
        if (LoginLimiter.blocked(nick)) return@post call.respond(HttpStatusCode.TooManyRequests, "Слишком много попыток, подождите 15 минут")
        val auth = b.s("auth")?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() } ?: return@post call.respond(HttpStatusCode.BadRequest)
        // Argon2 блокирует поток: считаем его в пуле ввода-вывода, а не в потоках обработки запросов.
        val r = withContext(Dispatchers.IO) { store.login(nick, auth) } ?: run { LoginLimiter.fail(nick); return@post call.respond(HttpStatusCode.Unauthorized, "Неверный ник или пароль") }
        call.ok(buildJsonObject { put("token", r.first); r.second?.let { put("keyBlob", it) } })
    }
    delete("/v1/auth/session") {
        call.bearer()?.let(store::logout)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/account/key") {
        val a = call.account() ?: return@get
        call.ok(buildJsonObject { store.keyBlob(a)?.let { put("keyBlob", it) } })
    }
    put("/v1/account/key") {
        val a = call.account() ?: return@put
        val blob = call.json()?.s("keyBlob") ?: return@put call.respond(HttpStatusCode.BadRequest)
        store.setKeyBlob(a, blob)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/account/vault") {
        val a = call.account() ?: return@get
        val v = store.vault(a)
        call.ok(buildJsonObject { put("version", v?.first ?: 0L); v?.let { put("blob", it.second) } })
    }
    put("/v1/account/vault") {
        val a = call.account() ?: return@put
        val b = call.json() ?: return@put call.respond(HttpStatusCode.BadRequest)
        val blob = b.s("blob") ?: return@put call.respond(HttpStatusCode.BadRequest)
        val expected = b.s("expected")?.toLongOrNull() ?: return@put call.respond(HttpStatusCode.BadRequest)
        if (blob.length > 128 * 1024) return@put call.respond(HttpStatusCode.PayloadTooLarge)
        val version = store.saveVault(a, expected, blob) ?: return@put call.respond(HttpStatusCode.Conflict, "Запись уже изменилась")
        call.ok(buildJsonObject { put("version", version) })
    }
    post("/v1/devices") {
        val a = call.account() ?: return@post
        val b = call.json() ?: return@post call.respond(HttpStatusCode.BadRequest)
        val id = b.s("deviceId") ?: return@post call.respond(HttpStatusCode.BadRequest)
        store.bindDevice(a, id, b.s("name").orEmpty().take(80), b.s("platform").orEmpty().take(80), b.s("replaces"))
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/devices") {
        val a = call.account() ?: return@get
        val arr = buildJsonArray {
            store.devices(a).forEach { d ->
                add(JsonObject(d.mapValues { (_, v) -> if (v is Long) JsonPrimitive(v) else JsonPrimitive(v as String?) }))
            }
        }
        call.respondText(arr.toString(), ContentType.Application.Json)
    }
    get("/v1/keys") {
        call.account() ?: return@get
        call.ok(JsonObject(API_KEYS.mapValues { JsonPrimitive(it.value) }))
    }
}
