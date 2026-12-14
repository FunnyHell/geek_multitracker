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
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** Отношение к другому пользователю с точки зрения текущего. */
enum class FriendStatus(val wire: String) { FRIEND("friend"), INCOMING("incoming"), OUTGOING("outgoing") }

data class FriendRow(val nick: String, val status: FriendStatus, val since: Long, val profileUpdatedAt: Long?)

/**
 * Друзья и открытые профили. В открытом виде сервер видит только их и «Сейчас» ([NowBoard]): профиль —
 * сводка статистики, которую пользователь сам публикует для друзей (синхронизация остаётся E2E).
 * Дружба взаимная: заявка → подтверждение. Профиль отдаётся только подтверждённым друзьям.
 * Таблицы лежат в accounts.db рядом с аккаунтами.
 */
class SocialStore(file: File) {
    private val conn: Connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}").apply {
        createStatement().use {
            it.execute("PRAGMA journal_mode = WAL")
            it.execute("PRAGMA busy_timeout = 5000")
            // Пара хранится один раз: a < b; requested_by — кто отправил заявку.
            it.execute(
                """CREATE TABLE IF NOT EXISTS friend_link (a INTEGER NOT NULL, b INTEGER NOT NULL, requested_by INTEGER NOT NULL,
                   accepted INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, accepted_at INTEGER, PRIMARY KEY (a, b))""",
            )
            it.execute("CREATE INDEX IF NOT EXISTS friend_link_b ON friend_link(b)")
            it.execute("CREATE TABLE IF NOT EXISTS profile (account_id INTEGER PRIMARY KEY, data TEXT NOT NULL, updated_at INTEGER NOT NULL)")
        }
    }

    private fun pair(x: Long, y: Long) = if (x < y) x to y else y to x

    @Synchronized
    fun idOf(nick: String): Long? =
        conn.prepareStatement("SELECT id FROM account WHERE nick = ?").use { it.setString(1, nick.trim()); it.executeQuery().use { r -> if (r.next()) r.getLong(1) else null } }

    @Synchronized
    fun nickOf(id: Long): String? =
        conn.prepareStatement("SELECT nick FROM account WHERE id = ?").use { it.setLong(1, id); it.executeQuery().use { r -> if (r.next()) r.getString(1) else null } }

    private fun link(me: Long, other: Long): Triple<Long, Boolean, Long>? {
        val (a, b) = pair(me, other)
        return conn.prepareStatement("SELECT requested_by, accepted, created_at FROM friend_link WHERE a = ? AND b = ?").use {
            it.setLong(1, a); it.setLong(2, b)
            it.executeQuery().use { r -> if (r.next()) Triple(r.getLong(1), r.getInt(2) == 1, r.getLong(3)) else null }
        }
    }

    /**
     * Заявка в друзья. Если тот уже звал нас — это подтверждение. Возвращает новое состояние с нашей стороны.
     */
    @Synchronized
    fun request(me: Long, other: Long): FriendStatus {
        require(me != other) { "self" }
        val now = System.currentTimeMillis()
        val existing = link(me, other)
        val (a, b) = pair(me, other)
        return when {
            existing == null -> {
                conn.prepareStatement("INSERT INTO friend_link(a, b, requested_by, created_at) VALUES (?, ?, ?, ?)").use {
                    it.setLong(1, a); it.setLong(2, b); it.setLong(3, me); it.setLong(4, now); it.executeUpdate()
                }
                FriendStatus.OUTGOING
            }
            existing.second -> FriendStatus.FRIEND
            existing.first == me -> FriendStatus.OUTGOING
            else -> { accept(me, other); FriendStatus.FRIEND }
        }
    }

    /** Подтвердить входящую заявку. false — заявки от [other] нет. */
    @Synchronized
    fun accept(me: Long, other: Long): Boolean {
        val l = link(me, other) ?: return false
        if (l.second) return true
        if (l.first == me) return false // свою заявку подтвердить нельзя
        val (a, b) = pair(me, other)
        conn.prepareStatement("UPDATE friend_link SET accepted = 1, accepted_at = ? WHERE a = ? AND b = ?").use {
            it.setLong(1, System.currentTimeMillis()); it.setLong(2, a); it.setLong(3, b); it.executeUpdate()
        }
        return true
    }

    /** Удалить из друзей, отклонить входящую или отозвать свою заявку. */
    @Synchronized
    fun remove(me: Long, other: Long): Boolean {
        val (a, b) = pair(me, other)
        return conn.prepareStatement("DELETE FROM friend_link WHERE a = ? AND b = ?").use { it.setLong(1, a); it.setLong(2, b); it.executeUpdate() > 0 }
    }

    @Synchronized
    fun areFriends(x: Long, y: Long): Boolean = link(x, y)?.second == true

    @Synchronized
    fun pendingOutgoing(me: Long): Int =
        conn.prepareStatement("SELECT COUNT(*) FROM friend_link WHERE requested_by = ? AND accepted = 0").use {
            it.setLong(1, me); it.executeQuery().use { r -> r.next(); r.getInt(1) }
        }

    @Synchronized
    fun list(me: Long): List<FriendRow> =
        conn.prepareStatement(
            """SELECT acc.nick, l.requested_by, l.accepted, COALESCE(l.accepted_at, l.created_at), p.updated_at
               FROM friend_link l
               JOIN account acc ON acc.id = CASE WHEN l.a = ? THEN l.b ELSE l.a END
               LEFT JOIN profile p ON p.account_id = acc.id AND l.accepted = 1
               WHERE l.a = ? OR l.b = ?
               ORDER BY l.accepted, acc.nick COLLATE NOCASE""",
        ).use {
            it.setLong(1, me); it.setLong(2, me); it.setLong(3, me)
            it.executeQuery().use { r ->
                buildList {
                    while (r.next()) {
                        val status = when {
                            r.getInt(3) == 1 -> FriendStatus.FRIEND
                            r.getLong(2) == me -> FriendStatus.OUTGOING
                            else -> FriendStatus.INCOMING
                        }
                        add(FriendRow(r.getString(1), status, r.getLong(4), r.getLong(5).takeIf { !r.wasNull() }))
                    }
                }
            }
        }

    @Synchronized
    fun putProfile(me: Long, data: String) {
        conn.prepareStatement(
            "INSERT INTO profile(account_id, data, updated_at) VALUES (?, ?, ?) ON CONFLICT(account_id) DO UPDATE SET data = excluded.data, updated_at = excluded.updated_at",
        ).use { it.setLong(1, me); it.setString(2, data); it.setLong(3, System.currentTimeMillis()); it.executeUpdate() }
    }

    @Synchronized
    fun deleteProfile(me: Long) =
        conn.prepareStatement("DELETE FROM profile WHERE account_id = ?").use { it.setLong(1, me); it.executeUpdate() }

    @Synchronized
    fun profile(id: Long): Pair<String, Long>? =
        conn.prepareStatement("SELECT data, updated_at FROM profile WHERE account_id = ?").use {
            it.setLong(1, id); it.executeQuery().use { r -> if (r.next()) r.getString(1) to r.getLong(2) else null }
        }
}

/** Профиль — сводка статистики, а не журнал: больше 512 КБ ему быть незачем. */
const val MAX_PROFILE_BYTES = 512 * 1024
private const val MAX_PENDING = 50

private suspend fun ApplicationCall.text(): String? = runCatching { receiveText() }.getOrNull()
private suspend fun ApplicationCall.ok(body: String) = respondText(body, ContentType.Application.Json)

/** Чей это запрос; без верного токена сам отвечает 401 и возвращает null. */
internal suspend fun ApplicationCall.me(accounts: AccountStore): Long? =
    request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()?.let(accounts::accountOf) ?: run { respond(HttpStatusCode.Unauthorized); null }

fun Route.social(accounts: AccountStore, social: SocialStore) {
    get("/v1/me") {
        val me = call.me(accounts) ?: return@get
        call.ok(buildJsonObject { put("nick", social.nickOf(me)); put("profileUpdatedAt", social.profile(me)?.second) }.toString())
    }
    get("/v1/friends") {
        val me = call.me(accounts) ?: return@get
        val arr = buildJsonArray {
            social.list(me).forEach { f ->
                add(buildJsonObject { put("nick", f.nick); put("status", f.status.wire); put("since", f.since); put("profileUpdatedAt", f.profileUpdatedAt) })
            }
        }
        call.ok(arr.toString())
    }
    post("/v1/friends") {
        val me = call.me(accounts) ?: return@post
        val nick = call.text()?.let { t -> runCatching { Json.parseToJsonElement(t).jsonObject["nick"]?.jsonPrimitive?.contentOrNull }.getOrNull() }?.trim()
            ?: return@post call.respond(HttpStatusCode.BadRequest)
        // Круг узкий (свои люди), поэтому понятная ошибка «нет такого ника» полезнее, чем скрытие факта существования.
        val other = social.idOf(nick) ?: return@post call.respond(HttpStatusCode.NotFound, "Нет пользователя с ником «$nick»")
        if (other == me) return@post call.respond(HttpStatusCode.BadRequest, "Это вы")
        if (!social.areFriends(me, other) && social.pendingOutgoing(me) >= MAX_PENDING) {
            return@post call.respond(HttpStatusCode.TooManyRequests, "Слишком много неотвеченных заявок")
        }
        val status = social.request(me, other)
        call.ok(buildJsonObject { put("nick", social.nickOf(other)); put("status", status.wire) }.toString())
    }
    post("/v1/friends/{nick}/accept") {
        val me = call.me(accounts) ?: return@post
        val other = social.idOf(call.parameters["nick"].orEmpty()) ?: return@post call.respond(HttpStatusCode.NotFound)
        if (!social.accept(me, other)) return@post call.respond(HttpStatusCode.NotFound, "Заявки нет")
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/v1/friends/{nick}") {
        val me = call.me(accounts) ?: return@delete
        val other = social.idOf(call.parameters["nick"].orEmpty()) ?: return@delete call.respond(HttpStatusCode.NotFound)
        social.remove(me, other)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/friends/{nick}/profile") {
        val me = call.me(accounts) ?: return@get
        val other = social.idOf(call.parameters["nick"].orEmpty()) ?: return@get call.respond(HttpStatusCode.NotFound)
        if (!social.areFriends(me, other)) return@get call.respond(HttpStatusCode.Forbidden, "Вы не друзья")
        val (data, at) = social.profile(other) ?: return@get call.respond(HttpStatusCode.NotFound, "Профиль не опубликован")
        call.response.headers.append("X-Profile-Updated-At", at.toString())
        call.ok(data)
    }
    put("/v1/profile") {
        val me = call.me(accounts) ?: return@put
        val body = call.text() ?: return@put call.respond(HttpStatusCode.BadRequest)
        if (body.toByteArray().size > MAX_PROFILE_BYTES) return@put call.respond(HttpStatusCode.PayloadTooLarge)
        if (runCatching { Json.parseToJsonElement(body) as JsonObject }.isFailure) return@put call.respond(HttpStatusCode.BadRequest, "Нужен JSON-объект")
        social.putProfile(me, body)
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/v1/profile") {
        val me = call.me(accounts) ?: return@delete
        social.deleteProfile(me)
        call.respond(HttpStatusCode.NoContent)
    }
}
