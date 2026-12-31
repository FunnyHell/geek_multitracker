package app.yearbook.relay

import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RelayLimitsTest {

    private fun tempDir() = Files.createTempDirectory("yearbook-relay").toFile()

    private val space = "0123456789abcdef0123456789abcdef"

    @Test
    fun quotasStopWritesBeforeTheDiskFills() {
        val dir = tempDir()
        try {
            val store = BlobStore(File(dir, "relay.db"), maxSpaceBytes = 100, maxTotalBytes = 150)
            assertTrue(store.append(space, ByteArray(60)) != null)
            assertNull(store.append(space, ByteArray(60)), "сверх квоты пространства")
            val other = "f".repeat(32)
            assertTrue(store.append(other, ByteArray(60)) != null)
            assertNull(store.append(other.replaceRange(0, 1, "e"), ByteArray(60)), "сверх квоты сервера")
            // Счёт переживает перезапуск: занятое читается из базы.
            assertNull(BlobStore(File(dir, "relay.db"), maxSpaceBytes = 100, maxTotalBytes = 150).append(space, ByteArray(60)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pageIsLimitedInBytesButAlwaysMakesProgress() {
        val dir = tempDir()
        try {
            val store = BlobStore(File(dir, "relay.db"))
            repeat(5) { store.append(space, ByteArray(40)) }
            assertEquals(2, store.read(space, 0, 50, maxBytes = 100).size)
            // Блоб больше границы всё равно отдаётся, иначе клиент застрял бы на нём.
            assertEquals(1, store.read(space, 0, 50, maxBytes = 10).size)
            assertEquals(5, store.read(space, 0, 50).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun oversizedBodyIsRejected() {
        val dir = tempDir()
        try {
            testApplication {
                application { relay(BlobStore(File(dir, "relay.db")), maxBlob = 1024) }
                assertEquals(HttpStatusCode.PayloadTooLarge, client.post("/v1/spaces/$space/blobs") { setBody(ByteArray(2048)) }.status)
                assertEquals(HttpStatusCode.BadRequest, client.post("/v1/spaces/$space/blobs") { setBody(ByteArray(0)) }.status)
                val ok = client.post("/v1/spaces/$space/blobs") { setBody(ByteArray(1024)) }
                assertEquals(HttpStatusCode.OK, ok.status)
                val page = client.get("/v1/spaces/$space/blobs").bodyAsBytes()
                assertEquals(1, page[0].toInt(), "один блоб в ответе")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun loginLimiterForgetsStaleNicks() {
        val t0 = 1_000_000_000L
        repeat(10_000) { LoginLimiter.fail("spray$it", now = t0) }
        // Через 16 минут старые неудачи не в счёт: новая запись вычищает устаревшие, а не копит их.
        LoginLimiter.fail("fresh", now = t0 + 16 * 60_000)
        assertTrue(LoginLimiter.size < 100, "осталось ${LoginLimiter.size}")
        repeat(9) { LoginLimiter.fail("fresh", now = t0 + 16 * 60_000) }
        assertTrue(LoginLimiter.blocked("fresh", now = t0 + 16 * 60_000))
    }

    @Test
    fun unusedSessionsExpireAndArePruned() {
        val dir = tempDir()
        try {
            var clock = 1_000_000_000L
            val day = 86_400_000L
            val store = AccountStore(File(dir, "accounts.db"), sessionTtlMs = 10 * day, now = { clock })
            val active = store.register("active", ByteArray(32), null)!!
            val idle = store.login("active", ByteArray(32))!!.first
            clock += 8 * day
            assertTrue(store.accountOf(active) != null, "пользовались недавно — продлевается")
            clock += 8 * day
            assertTrue(store.accountOf(active) != null, "срок считается от последнего обращения, а не от входа")
            assertNull(store.accountOf(idle), "16 дней без обращений — токен не принимается")
            assertEquals(1, store.pruneSessions())
            assertTrue(store.accountOf(active) != null)
        } finally {
            dir.deleteRecursively()
        }
    }
}
