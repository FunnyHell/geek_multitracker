package app.yearbook.relay

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.concurrent.ConcurrentHashMap

/**
 * «Сейчас»: последнее состояние каждого аккаунта — во что играет и что слушает. Живёт только в памяти и [ttlMs]:
 * ни на диск, ни в историю не попадает, перезапуск сервера его стирает. Видят его подтверждённые друзья.
 */
class NowBoard(private val ttlMs: Long = TTL_MS, private val nowMs: () -> Long = System::currentTimeMillis) {
    class State(val data: JsonObject, val at: Long)

    private val states = ConcurrentHashMap<Long, State>()

    fun put(account: Long, data: JsonObject) {
        val now = nowMs()
        states.values.removeIf { now - it.at > ttlMs }
        states[account] = State(data, now)
    }

    fun clear(account: Long) { states.remove(account) }

    /** Состояние и его возраст: часы у друзей могут идти по-разному, поэтому отдаём возраст, а не время. */
    fun get(account: Long): Pair<JsonObject, Long>? {
        val s = states[account] ?: return null
        val age = nowMs() - s.at
        return if (age > ttlMs) null else s.data to age.coerceAtLeast(0)
    }

    companion object {
        /** Клиент обновляет состояние раз в минуту: три пропуска подряд — он выключен или без сети. */
        const val TTL_MS = 3 * 60_000L
    }
}

/** Название игры и трека — больше двух килобайт им быть незачем. */
const val MAX_NOW_BYTES = 2 * 1024

fun Route.now(accounts: AccountStore, social: SocialStore, board: NowBoard) {
    put("/v1/now") {
        val me = call.me(accounts) ?: return@put
        val body = runCatching { call.receiveText() }.getOrNull() ?: return@put call.respond(HttpStatusCode.BadRequest)
        if (body.toByteArray().size > MAX_NOW_BYTES) return@put call.respond(HttpStatusCode.PayloadTooLarge)
        val data = runCatching { Json.parseToJsonElement(body) as JsonObject }.getOrNull()
            ?: return@put call.respond(HttpStatusCode.BadRequest, "Нужен JSON-объект")
        board.put(me, data)
        call.respond(HttpStatusCode.NoContent)
    }
    delete("/v1/now") {
        val me = call.me(accounts) ?: return@delete
        board.clear(me)
        call.respond(HttpStatusCode.NoContent)
    }
    get("/v1/now") {
        val me = call.me(accounts) ?: return@get
        val arr = buildJsonArray {
            for (f in social.list(me)) {
                if (f.status != FriendStatus.FRIEND) continue
                val (data, age) = social.idOf(f.nick)?.let(board::get) ?: continue
                add(buildJsonObject { put("nick", f.nick); put("ageMs", age); put("now", data) })
            }
        }
        call.respondText(arr.toString(), ContentType.Application.Json)
    }
}
