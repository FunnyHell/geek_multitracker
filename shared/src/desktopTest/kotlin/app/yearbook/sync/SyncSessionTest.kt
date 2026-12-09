package app.yearbook.sync

import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SyncSessionTest {

    private class Pipe(val incoming: Channel<ByteArray>, val outgoing: Channel<ByteArray>) : FrameChannel {
        val sentFrames = ArrayList<ByteArray>()
        override suspend fun send(frame: ByteArray) { sentFrames += frame; outgoing.send(frame) }
        override suspend fun receive(): ByteArray = incoming.receive()
    }

    private fun pipes(): Pair<Pipe, Pipe> {
        val ab = Channel<ByteArray>(Channel.UNLIMITED)
        val ba = Channel<ByteArray>(Channel.UNLIMITED)
        return Pipe(ba, ab) to Pipe(ab, ba)
    }

    private class Node(name: String) {
        val sql = JdbcSqlPort.withSchema()
        val identity = DeviceIdentity.load(sql) { 1_000L }
        val writer = SyncWriter(sql, identity) { 1_000L }
        val engine = SyncEngine(sql, identity.hlc) { 1_000L }
        val session = SyncSession(engine, identity.deviceId, name)
        fun habits(): Long = sql.query("SELECT COUNT(*) FROM habit") { it.long(0)!! }.first()
    }

    private fun Node.addHabits(n: Int, prefix: String) = repeat(n) { i ->
        writer.write {
            upsert(
                "habit",
                mapOf(
                    "id" to "$prefix-$i", "name" to "Привычка $i", "category" to "STUDY", "unit" to "TIME",
                    "color_argb" to 1L, "icon" to "i",
                ),
            )
        }
    }

    @Test
    fun pairedDevicesExchangeEverythingOverEncryptedChannel() = runBlocking {
        val pc = Node("ПК")
        val phone = Node("Телефон")
        pc.addHabits(1200, "pc")
        phone.addHabits(3, "ph")
        val secret = ByteArray(32) { it.toByte() }
        val (clientPipe, serverPipe) = pipes()

        val server = async { pc.session.runServer(serverPipe) { if (it == phone.identity.deviceId) secret else null } }
        val client = phone.session.runClient(clientPipe, secret)
        val serverReport = server.await()

        assertEquals(1203L, pc.habits())
        assertEquals(1203L, phone.habits())
        assertEquals(1200, serverReport.sent)
        assertEquals("ПК", client.peer.displayName)
        assertEquals(phone.identity.deviceId, serverReport.peer.deviceId)
        // Полезная нагрузка не видна в кадрах в открытом виде.
        val plain = "Привычка".encodeToByteArray()
        assertTrue(serverPipe.sentFrames.drop(1).none { frame -> frame.indexOfSlice(plain) >= 0 })
    }

    @Test
    fun wrongSecretIsRejected() {
        runBlocking {
            val pc = Node("ПК")
            val phone = Node("Телефон")
            val (clientPipe, serverPipe) = pipes()
            val server = async {
                runCatching { pc.session.runServer(serverPipe) { ByteArray(32) { 1 } } }
            }
            assertFailsWith<SyncProtocolException> { phone.session.runClient(clientPipe, ByteArray(32) { 2 }) }
            server.cancel()
        }
    }

    private fun ByteArray.indexOfSlice(needle: ByteArray): Int {
        outer@ for (i in 0..size - needle.size) {
            for (j in needle.indices) if (this[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
