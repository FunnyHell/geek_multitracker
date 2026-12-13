package app.yearbook.sync

import app.yearbook.testing.JdbcSqlPort
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RelaySyncTest {

    /** Relay в памяти: видит только непрозрачные блобы. */
    private class FakeRelay : RelayApi {
        val spaces = HashMap<String, MutableList<Pair<Long, ByteArray>>>()
        private var nextId = 1L
        override suspend fun push(space: String, blob: ByteArray): Long =
            nextId++.also { spaces.getOrPut(space) { ArrayList() } += it to blob }
        override suspend fun pull(space: String, after: Long, limit: Int) =
            spaces[space].orEmpty().filter { it.first > after }.take(limit)
    }

    private class Node(config: RelayConfig) {
        val sql = JdbcSqlPort.withSchema()
        val identity = DeviceIdentity.load(sql) { 1_000L }
        val writer = SyncWriter(sql, identity) { 1_000L }
        val engine = SyncEngine(sql, identity.hlc) { 1_000L }
        val relay = RelaySync(sql, engine, identity.deviceId, config)
        fun habit(id: String) = writer.write {
            upsert("habit", mapOf("id" to id, "name" to "Секретная привычка $id", "category" to "CUSTOM", "unit" to "TIME", "color_argb" to 0L, "icon" to "x"))
        }
        fun count() = sql.query("SELECT COUNT(*) FROM habit") { it.long(0)!! }.first()
    }

    @Test
    fun devicesExchangeThroughBlindRelay() = runBlocking {
        val config = RelayConfig.generate("https://relay.example")
        val server = FakeRelay()
        val pc = Node(config)
        val phone = Node(config)
        repeat(7) { pc.habit("pc$it") }
        phone.habit("ph0")

        pc.relay.syncOnce(server, batchSize = 3)
        val report = phone.relay.syncOnce(server, batchSize = 3)
        pc.relay.syncOnce(server, batchSize = 3)

        assertEquals(8L, pc.count())
        assertEquals(8L, phone.count())
        assertEquals(1, report.pushed)
        // Повторный прогон ничего не выкладывает и не применяет.
        val again = pc.relay.syncOnce(server)
        assertEquals(0, again.pushed)
        assertEquals(0, again.applied.applied)
        // Сервер не видит открытого текста.
        val plain = "Секретная".encodeToByteArray()
        assertTrue(server.spaces.values.flatten().none { (_, blob) -> blob.decodeToString().contains("Секретная") || blob.size < plain.size })
    }

    /** По этому признаку телефон решает, нужно ли что-то отправлять при закрытии. */
    @Test
    fun knowsAboutUnsentChanges() = runBlocking {
        val config = RelayConfig.generate("https://relay.example")
        val server = FakeRelay()
        val pc = Node(config)
        val phone = Node(config)
        assertEquals(false, phone.relay.hasUnsent(), "пустое устройство")
        pc.habit("a")
        assertTrue(pc.relay.hasUnsent())
        pc.relay.syncOnce(server)
        assertEquals(false, pc.relay.hasUnsent())
        phone.relay.syncOnce(server)
        assertEquals(false, phone.relay.hasUnsent(), "чужие изменения пересылать не нужно")
    }

    @Test
    fun relayLinkRoundTrips() {
        val c = RelayConfig.generate("https://relay.example/")
        val back = assertNotNull(RelayConfig.parse(c.toUri()))
        assertEquals(c, back)
        assertEquals(c.spaceId, back.spaceId)
        val offer = PairingOffer.create("dev-1", "192.168.1.5", 47810)
        assertEquals(offer, PairingOffer.parse(offer.toUri()))
    }
}
