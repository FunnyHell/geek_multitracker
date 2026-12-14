package app.yearbook.relay

import io.ktor.client.HttpClient
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class SocialTest {

    private fun withServer(board: NowBoard = NowBoard(), block: suspend ApplicationTestBuilder.() -> Unit) {
        val dir = Files.createTempDirectory("yearbook-relay").toFile()
        try {
            testApplication {
                val accounts = AccountStore(File(dir, "accounts.db"))
                application { relay(BlobStore(File(dir, "relay.db")), 1024 * 1024, accounts, true, SocialStore(File(dir, "accounts.db")), board) }
                block()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun HttpClient.register(nick: String): String {
        val auth = Base64.getEncoder().encodeToString(Random.nextBytes(32))
        val r = post("/v1/auth/register") { setBody("""{"nick":"$nick","auth":"$auth"}""") }
        assertEquals(HttpStatusCode.OK, r.status, r.bodyAsText())
        return Json.parseToJsonElement(r.bodyAsText()).jsonObject["token"]!!.jsonPrimitive.content
    }

    private suspend fun HttpClient.friends(token: String): Map<String, String> =
        Json.parseToJsonElement(get("/v1/friends") { header("Authorization", "Bearer $token") }.bodyAsText()).jsonArray
            .associate { it.jsonObject["nick"]!!.jsonPrimitive.content to it.jsonObject["status"]!!.jsonPrimitive.content }

    @Test
    fun connectionsVaultIsPrivateAndVersioned() = withServer {
        val alice = client.register("alice")
        val bob = client.register("bob")
        suspend fun read(t: String) = Json.parseToJsonElement(client.get("/v1/account/vault") { header("Authorization", "Bearer $t") }.bodyAsText()).jsonObject
        suspend fun save(t: String, expected: Long, blob: String) =
            client.put("/v1/account/vault") { header("Authorization", "Bearer $t"); setBody("""{"expected":$expected,"blob":"$blob"}""") }.status

        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/account/vault").status)
        assertEquals("0", read(alice)["version"]!!.jsonPrimitive.content)
        assertEquals(HttpStatusCode.OK, save(alice, 0, "one"))
        assertEquals(HttpStatusCode.Conflict, save(alice, 0, "stale"), "старую версию не записать")
        assertEquals(HttpStatusCode.OK, save(alice, 1, "two"))
        assertEquals("two", read(alice)["blob"]!!.jsonPrimitive.content)
        assertEquals(null, read(bob)["blob"], "чужую запись не видно")
        assertEquals(HttpStatusCode.PayloadTooLarge, save(alice, 2, "x".repeat(200_000)))
    }

    @Test
    fun nowIsSeenByFriendsOnlyAndExpires() {
        var clock = 1_000_000L
        withServer(NowBoard { clock }) {
            val alice = client.register("alice")
            val bob = client.register("bob")
            suspend fun now(t: String) = client.get("/v1/now") { header("Authorization", "Bearer $t") }.bodyAsText()
            suspend fun say(t: String, body: String) = client.put("/v1/now") { header("Authorization", "Bearer $t"); setBody(body) }.status

            assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/now").status)
            assertEquals(HttpStatusCode.Unauthorized, client.put("/v1/now") { setBody("{}") }.status)
            assertEquals(HttpStatusCode.NoContent, say(bob, """{"game":{"n":"Deadlock"}}"""))
            assertEquals("[]", now(alice), "не друг не видит")
            client.post("/v1/friends") { header("Authorization", "Bearer $alice"); setBody("""{"nick":"bob"}""") }
            assertEquals("[]", now(alice), "заявка ещё не дружба")
            client.post("/v1/friends/alice/accept") { header("Authorization", "Bearer $bob") }

            clock += 30_000
            assertEquals("""[{"nick":"bob","ageMs":30000,"now":{"game":{"n":"Deadlock"}}}]""", now(alice))
            assertEquals("[]", now(bob), "своё состояние в списке друзей не нужно")
            clock += NowBoard.TTL_MS
            assertEquals("[]", now(alice), "старое состояние не показывается")

            say(bob, """{"music":{"n":"Song"}}""")
            assertEquals(HttpStatusCode.NoContent, client.delete("/v1/now") { header("Authorization", "Bearer $bob") }.status)
            assertEquals("[]", now(alice))
            assertEquals(HttpStatusCode.BadRequest, say(bob, "[1]"))
            assertEquals(HttpStatusCode.PayloadTooLarge, say(bob, "{\"x\":\"" + "a".repeat(MAX_NOW_BYTES) + "\"}"))
            say(bob, "{}")
            client.delete("/v1/friends/bob") { header("Authorization", "Bearer $alice") }
            assertEquals("[]", now(alice), "после удаления из друзей не видно")
        }
    }

    @Test
    fun requestAcceptAndProfileVisibility() = withServer {
        val alice = client.register("alice")
        val bob = client.register("Bob")
        val carol = client.register("carol")
        fun auth(t: String): io.ktor.client.request.HttpRequestBuilder.() -> Unit = { header("Authorization", "Bearer $t") }

        // Без токена — 401, неизвестный ник — 404, сам себя — 400.
        assertEquals(HttpStatusCode.Unauthorized, client.get("/v1/friends").status)
        assertEquals(HttpStatusCode.NotFound, client.post("/v1/friends") { auth(alice)(); setBody("""{"nick":"nobody"}""") }.status)
        assertEquals(HttpStatusCode.BadRequest, client.post("/v1/friends") { auth(alice)(); setBody("""{"nick":"ALICE"}""") }.status)

        // Заявка: у Алисы исходящая, у Боба входящая (ник без учёта регистра).
        val r = client.post("/v1/friends") { auth(alice)(); setBody("""{"nick":"bob"}""") }
        assertEquals("outgoing", Json.parseToJsonElement(r.bodyAsText()).jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals(mapOf("Bob" to "outgoing"), client.friends(alice))
        assertEquals(mapOf("alice" to "incoming"), client.friends(bob))

        // Профиль Боба Алисе не виден, пока заявка не принята; свою заявку принять нельзя.
        assertEquals(HttpStatusCode.NoContent, client.put("/v1/profile") { auth(bob)(); setBody("""{"v":1,"total":42}""") }.status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/v1/friends/Bob/profile") { auth(alice)() }.status)
        assertEquals(HttpStatusCode.NotFound, client.post("/v1/friends/Bob/accept") { auth(alice)() }.status)

        assertEquals(HttpStatusCode.NoContent, client.post("/v1/friends/alice/accept") { auth(bob)() }.status)
        assertEquals(mapOf("Bob" to "friend"), client.friends(alice))
        val p = client.get("/v1/friends/Bob/profile") { auth(alice)() }
        assertEquals(HttpStatusCode.OK, p.status)
        assertEquals(42, Json.parseToJsonElement(p.bodyAsText()).jsonObject["total"]!!.jsonPrimitive.content.toInt())
        // Профиль друга, который ничего не опубликовал, — 404; чужому (не другу) — 403.
        assertEquals(HttpStatusCode.NotFound, client.get("/v1/friends/alice/profile") { auth(bob)() }.status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/v1/friends/Bob/profile") { auth(carol)() }.status)

        // Встречные заявки сразу делают друзьями.
        client.post("/v1/friends") { auth(carol)(); setBody("""{"nick":"alice"}""") }
        val back = client.post("/v1/friends") { auth(alice)(); setBody("""{"nick":"carol"}""") }
        assertEquals("friend", Json.parseToJsonElement(back.bodyAsText()).jsonObject["status"]!!.jsonPrimitive.content)

        // Удаление из друзей закрывает профиль; снятый профиль больше не отдаётся.
        assertEquals(HttpStatusCode.NoContent, client.delete("/v1/friends/alice") { auth(bob)() }.status)
        assertEquals(HttpStatusCode.Forbidden, client.get("/v1/friends/Bob/profile") { auth(alice)() }.status)
        assertEquals(mapOf("carol" to "friend"), client.friends(alice))
        assertEquals(HttpStatusCode.NoContent, client.delete("/v1/profile") { auth(bob)() }.status)

        // Слишком большой профиль и не-JSON отклоняются.
        val huge = "{\"x\":\"" + "a".repeat(MAX_PROFILE_BYTES) + "\"}"
        assertEquals(HttpStatusCode.PayloadTooLarge, client.put("/v1/profile") { auth(bob)(); setBody(huge) }.status)
        assertEquals(HttpStatusCode.BadRequest, client.put("/v1/profile") { auth(bob)(); setBody("[1,2]") }.status)

        val me = client.get("/v1/me") { auth(bob)() }
        assertEquals("Bob", Json.parseToJsonElement(me.bodyAsText()).jsonObject["nick"]!!.jsonPrimitive.content)
    }
}
