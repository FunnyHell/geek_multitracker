package app.yearbook.relay

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.Application
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receive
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
 * RELAY_MAX_BLOB_MB (8), RELAY_REGISTRATION (open|closed, по умолчанию open), TMDB_API_KEY, RAWG_API_KEY
 * (раздаются вошедшим пользователям вместо ключей, вшитых в приложение).
 * Друзья и открытые профили — в [SocialStore] (accounts.db).
 */
fun main() {
    val port = System.getenv("RELAY_PORT")?.toInt() ?: 8090
    val dataDir = File(System.getenv("RELAY_DATA") ?: "relay-data").apply { mkdirs() }
    val store = BlobStore(File(dataDir, "relay.db"))
    store.prune(retentionDays = System.getenv("RELAY_RETENTION_DAYS")?.toInt() ?: 120)
    val maxBlob = (System.getenv("RELAY_MAX_BLOB_MB")?.toInt() ?: 8) * 1024 * 1024
    val accounts = AccountStore(File(dataDir, "accounts.db"))
    val social = SocialStore(File(dataDir, "accounts.db"))
    val registration = System.getenv("RELAY_REGISTRATION") != "closed"
    println("Yearbook server: порт $port, данные ${dataDir.absolutePath}, регистрация ${if (registration) "открыта" else "закрыта"}")
    embeddedServer(CIO, port = port) { relay(store, maxBlob, accounts, registration, social) }.start(wait = true)
}

private val SPACE = Regex("^[0-9a-f]{32}$")

fun Application.relay(store: BlobStore, maxBlob: Int, accounts: AccountStore? = null, registration: Boolean = true, social: SocialStore? = null, board: NowBoard = NowBoard()) {
    routing {
        accounts?.let { accounts(it, registration) }
        if (accounts != null && social != null) { social(accounts, social); now(accounts, social, board) }
        post("/v1/spaces/{space}/blobs") {
            val space = call.parameters["space"].orEmpty()
            if (!SPACE.matches(space)) return@post call.respond(HttpStatusCode.BadRequest)
            val body = call.receive<ByteArray>()
            if (body.isEmpty() || body.size > maxBlob) return@post call.respond(HttpStatusCode.PayloadTooLarge)
            call.respondText(store.append(space, body).toString())
        }
        get("/v1/spaces/{space}/blobs") {
            val space = call.parameters["space"].orEmpty()
            if (!SPACE.matches(space)) return@get call.respond(HttpStatusCode.BadRequest)
            val after = call.request.queryParameters["after"]?.toLongOrNull() ?: 0L
            val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 50).coerceIn(1, 200)
            call.respondBytes(encode(store.read(space, after, limit)))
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

class BlobStore(file: File) {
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

    @Synchronized
    fun append(space: String, data: ByteArray): Long =
        conn.prepareStatement("INSERT INTO blob(space, created_at, data) VALUES (?, ?, ?)").use { st ->
            st.setString(1, space); st.setLong(2, System.currentTimeMillis()); st.setBytes(3, data)
            st.executeUpdate()
            conn.createStatement().use { s -> s.executeQuery("SELECT last_insert_rowid()").use { it.next(); it.getLong(1) } }
        }

    @Synchronized
    fun read(space: String, after: Long, limit: Int): List<Pair<Long, ByteArray>> =
        conn.prepareStatement("SELECT id, data FROM blob WHERE space = ? AND id > ? ORDER BY id LIMIT ?").use { st ->
            st.setString(1, space); st.setLong(2, after); st.setInt(3, limit)
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1) to rs.getBytes(2)) } }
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
    }
}
