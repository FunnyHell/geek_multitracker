package app.yearbook.relay

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.contentLength
import io.ktor.server.request.receiveChannel
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/**
 * Self-hosted relay. Хранит непрозрачные блобы в SQLite по «пространствам» и отдаёт их по курсору.
 * Ключей не знает: идентификатор пространства выводится клиентами из ключа (HKDF), данные зашифрованы
 * ChaCha20-Poly1305. Ставится за обратный прокси с TLS (Caddy/nginx).
 *
 * Переменные окружения: RELAY_PORT (8090), RELAY_DATA (./relay-data), RELAY_RETENTION_DAYS (120),
 * RELAY_MAX_BLOB_MB (8), RELAY_MAX_SPACE_MB (1024), RELAY_MAX_TOTAL_MB (10240),
 * RELAY_SESSION_DAYS (90, срок жизни неиспользуемого токена входа), RELAY_REGISTRATION (open|closed, по умолчанию open), TMDB_API_KEY, RAWG_API_KEY
 * (раздаются вошедшим пользователям вместо ключей, вшитых в приложение).
 * Друзья и открытые профили — в [SocialStore] (accounts.db).
 */
fun main() {
    val port = System.getenv("RELAY_PORT")?.toInt() ?: 8090
    val dataDir = File(System.getenv("RELAY_DATA") ?: "relay-data").apply { mkdirs() }
    val mb = 1024L * 1024
    val store = BlobStore(
        File(dataDir, "relay.db"),
        maxSpaceBytes = (System.getenv("RELAY_MAX_SPACE_MB")?.toLong() ?: 1024) * mb,
        maxTotalBytes = (System.getenv("RELAY_MAX_TOTAL_MB")?.toLong() ?: 10_240) * mb,
    )
    val retentionDays = System.getenv("RELAY_RETENTION_DAYS")?.toInt() ?: 120
    val maxBlob = (System.getenv("RELAY_MAX_BLOB_MB")?.toInt() ?: 8) * 1024 * 1024
    val sessionDays = System.getenv("RELAY_SESSION_DAYS")?.toLong() ?: SESSION_TTL_DAYS
    val accounts = AccountStore(File(dataDir, "accounts.db"), sessionTtlMs = sessionDays * 86_400_000L)
    fun prune() {
        runCatching { store.prune(retentionDays) }.onFailure { println("Чистка старых блобов не удалась: ${it.message}") }
        runCatching { accounts.pruneSessions() }.onFailure { println("Чистка старых сессий не удалась: ${it.message}") }
    }
    prune()
    // Сервер живёт месяцами без перезапуска: чистка только при старте копила бы старое без конца.
    kotlin.concurrent.fixedRateTimer("relay-prune", daemon = true, initialDelay = PRUNE_EVERY_MS, period = PRUNE_EVERY_MS) { prune() }
    val social = SocialStore(File(dataDir, "accounts.db"))
    val registration = System.getenv("RELAY_REGISTRATION") != "closed"
    println("Yearbook server: порт $port, данные ${dataDir.absolutePath}, регистрация ${if (registration) "открыта" else "закрыта"}")
    embeddedServer(CIO, port = port) { relay(store, maxBlob, accounts, registration, social) }.start(wait = true)
}

private val SPACE = Regex("^[0-9a-f]{32}$")

private const val PRUNE_EVERY_MS = 24 * 3_600_000L

/**
 * Сколько байт блобов отдаётся за один GET. Клиент дочитывает следующими запросами, пока не получит пустую страницу,
 * поэтому граница только защищает память сервера: 200 блобов по 8 МБ — это 1,6 ГБ в одном ответе.
 */
const val MAX_PAGE_BYTES = 16 * 1024 * 1024

fun Application.relay(store: BlobStore, maxBlob: Int, accounts: AccountStore? = null, registration: Boolean = true, social: SocialStore? = null, board: NowBoard = NowBoard()) {
    routing {
        accounts?.let { accounts(it, registration) }
        if (accounts != null && social != null) { social(accounts, social); now(accounts, social, board) }
        post("/v1/spaces/{space}/blobs") {
            val space = call.parameters["space"].orEmpty()
            if (!SPACE.matches(space)) return@post call.respond(HttpStatusCode.BadRequest)
            // Размер проверяется до чтения: тело в гигабайт не должно целиком оказаться в памяти.
            if ((call.request.contentLength() ?: 0) > maxBlob) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            val body = call.receiveChannel().readRemaining(maxBlob + 1L).readByteArray()
            if (body.size > maxBlob) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            if (body.isEmpty()) return@post call.respond(HttpStatusCode.BadRequest)
            when (val id = store.append(space, body)) {
                null -> call.respond(HttpStatusCode.InsufficientStorage, "Место на сервере для этих данных закончилось")
                else -> call.respondText(id.toString())
            }
        }
        get("/v1/spaces/{space}/blobs") {
            val space = call.parameters["space"].orEmpty()
            if (!SPACE.matches(space)) return@get call.respond(HttpStatusCode.BadRequest)
            val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0L
            val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 200)
            call.respondBytes(encode(store.read(space, after, limit, MAX_PAGE_BYTES)))
        }
        get("/health") { call.respondText("ok") }
    }
}

private fun encode(items: List<Pair<Long, ByteArray>>): ByteArray {
    val out = ByteArrayOutputStream()
    fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }
    varint(items.size.toLong())
    for ((id, blob) in items) { varint(id); varint(blob.size.toLong()); out.write(blob) }
    return out.toByteArray()
}

/**
 * Хранилище блобов. Писать может любой, кто знает id пространства (его выводят из ключа синхронизации, вход не нужен),
 * поэтому место ограничено: [maxSpaceBytes] на пространство и [maxTotalBytes] на весь сервер. Сверх — отказ, а не полный диск.
 */
class BlobStore(file: File, private val maxSpaceBytes: Long = Long.MAX_VALUE, private val maxTotalBytes: Long = Long.MAX_VALUE) {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use {
            it.execute("PRAGMA journal_mode = WAL")
            it.execute(
                "CREATE TABLE IF NOT EXISTS blob (id INTEGER PRIMARY KEY AUTOINCREMENT, space TEXT NOT NULL, " +
                    "created_at INTEGER NOT NULL, data BLOB NOT NULL)",
            )
            it.execute("CREATE INDEX IF NOT EXISTS blob_space ON blob(space, id)")
        }
    }

    /** Занято по пространствам; считается при открытии и после чистки, дальше ведётся в памяти. */
    private val usage = HashMap<String, Long>()
    private var total = 0L

    init { recount() }

    private fun recount() {
        usage.clear()
        conn.createStatement().use { st ->
            st.executeQuery("SELECT space, SUM(length(data)) FROM blob GROUP BY space").use { rs -> while (rs.next()) usage[rs.getString(1)] = rs.getLong(2) }
        }
        total = usage.values.sum()
    }

    /** id блоба, либо null, если пространству или серверу не хватает места. */
    @Synchronized
    fun append(space: String, data: ByteArray): Long? {
        val used = usage[space] ?: 0L
        if (used + data.size > maxSpaceBytes || total + data.size > maxTotalBytes) return null
        val id = conn.prepareStatement("INSERT INTO blob(space, created_at, data) VALUES (?, ?, ?)").use { st ->
            st.setString(1, space); st.setLong(2, System.currentTimeMillis()); st.setBytes(3, data)
            st.executeUpdate()
            conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
        }
        usage[space] = used + data.size
        total += data.size
        return id
    }

    /** До [limit] блобов после [after], но не больше [maxBytes] в сумме (первый отдаётся всегда). */
    @Synchronized
    fun read(space: String, after: Long, limit: Int, maxBytes: Int = Int.MAX_VALUE): List<Pair<Long, ByteArray>> =
        conn.prepareStatement("SELECT id, data FROM blob WHERE space = ? AND id > ? ORDER BY id LIMIT ?").use { st ->
            st.setString(1, space); st.setLong(2, after); st.setInt(3, limit)
            st.executeQuery().use { rs ->
                buildList {
                    var bytes = 0L
                    while (rs.next()) {
                        val data = rs.getBytes(2)
                        if (isNotEmpty() && bytes + data.size > maxBytes) break
                        add(rs.getLong(1) to data)
                        bytes += data.size
                    }
                }
            }
        }

    /**
     * Удаляет старые блобы. Устройство, не выходившее на связь дольше срока хранения, догонит остальные
     * по LAN или после повторного сопряжения — полный журнал есть на каждом устройстве.
     */
    @Synchronized
    fun prune(retentionDays: Int) {
        conn.prepareStatement("DELETE FROM blob WHERE created_at < ?").use {
            it.setLong(1, System.currentTimeMillis() - retentionDays * 86_400_000L)
            it.executeUpdate()
        }
        recount()
    }
}
