package app.yearbook.sync

import app.yearbook.core.Ids
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SyncEngineTest {

    private class Node(startMs: Long) {
        var now = startMs
        val sql = JdbcSqlPort.withSchema()
        val identity = DeviceIdentity.load(sql) { now }
        val writer = SyncWriter(sql, identity) { now }
        val engine = SyncEngine(sql, identity.hlc) { now }

        fun habitName(id: String): String? =
            sql.query("SELECT name FROM habit WHERE id = ? AND is_deleted = 0", listOf(id)) { it.string(0) }.firstOrNull()

        fun count(table: String): Long = sql.query("SELECT COUNT(*) FROM $table WHERE is_deleted = 0") { it.long(0)!! }.first()
    }

    private fun habit(id: String, name: String) = mapOf(
        "id" to id, "name" to name, "category" to "BOOK", "unit" to "TIME", "color_argb" to 0xFF00FF00L, "icon" to "book",
    )

    /** Полный обмен в обе стороны батчами, пока векторы не сравняются. */
    private fun syncPair(a: Node, b: Node, batch: Int = 3) {
        repeat(100) {
            val toB = a.engine.changesFor(b.engine.localVector(), batch)
            val toA = b.engine.changesFor(a.engine.localVector(), batch)
            if (toB.isEmpty() && toA.isEmpty()) return
            b.engine.apply(toB)
            a.engine.apply(toA)
        }
        error("Синхронизация не сошлась")
    }

    @Test
    fun writesAreRecordedWithIncreasingSequence() {
        val a = Node(1_000)
        a.writer.write { upsert("habit", habit("h1", "Чтение")) }
        a.writer.write { upsert("habit", habit("h2", "Спорт")) }
        val seqs = a.sql.query("SELECT origin_seq FROM change_log ORDER BY origin_seq") { it.long(0)!! }
        assertEquals(listOf(1L, 2L), seqs)
        assertEquals(mapOf(a.identity.deviceId to 2L), a.engine.localVector())
    }

    @Test
    fun twoDevicesConvergeAndLastWriterWins() {
        val a = Node(1_000)
        val b = Node(1_000)
        a.writer.write { upsert("habit", habit("h1", "Чтение")) }
        b.writer.write { upsert("habit", habit("h2", "Спорт")) }
        syncPair(a, b)
        assertEquals("Спорт", a.habitName("h2"))
        assertEquals("Чтение", b.habitName("h1"))

        // Конкурентное редактирование: B правит позже по времени — побеждает B на обоих устройствах.
        a.now = 2_000; a.writer.write { upsert("habit", habit("h1", "Чтение A")) }
        b.now = 3_000; b.writer.write { upsert("habit", habit("h1", "Чтение B")) }
        syncPair(a, b)
        assertEquals("Чтение B", a.habitName("h1"))
        assertEquals("Чтение B", b.habitName("h1"))
    }

    @Test
    fun staleUpdateDoesNotOverwriteNewerRow() {
        val a = Node(5_000)
        val b = Node(1_000)
        a.writer.write { upsert("habit", habit("h1", "Новое")) }
        syncPair(a, b)
        b.now = 1_500
        b.writer.write { upsert("habit", habit("h1", "Правка после синхронизации")) }
        syncPair(a, b)
        // B увидел изменение A, поэтому его HLC выше, несмотря на отстающие часы.
        assertEquals("Правка после синхронизации", a.habitName("h1"))
    }

    @Test
    fun changesTravelTransitivelyThroughIntermediateDevice() {
        val pc = Node(1_000)
        val phone = Node(1_000)
        val laptop = Node(1_000)
        pc.writer.write { upsert("habit", habit("h1", "С ПК")) }
        syncPair(pc, phone)
        syncPair(phone, laptop)
        assertEquals("С ПК", laptop.habitName("h1"))
        assertEquals(pc.engine.localVector(), laptop.engine.localVector())
    }

    @Test
    fun cloudDataLoadedOnTwoDevicesCollapsesIntoOneRow() {
        val a = Node(1_000)
        val b = Node(1_000)
        val acc = Ids.account("STEAM", "7656")
        val snapshotId = Ids.steamSnapshot(acc, 570, "2026-12-08")
        fun snap(minutes: Long) = mapOf(
            "id" to snapshotId, "account_id" to acc, "app_id" to 570L, "game_id" to Ids.gameBySteam(570),
            "local_date" to "2026-12-08", "playtime_forever_min" to minutes, "captured_at" to 1_000L,
        )
        a.writer.write { upsert("steam_playtime_snapshot", snap(100)) }
        b.now = 2_000
        b.writer.write { upsert("steam_playtime_snapshot", snap(130)) }
        syncPair(a, b)
        assertEquals(1, a.count("steam_playtime_snapshot"))
        assertEquals(
            130L,
            a.sql.query("SELECT playtime_forever_min FROM steam_playtime_snapshot") { it.long(0) }.first(),
        )
    }

    @Test
    fun softDeletePropagates() {
        val a = Node(1_000)
        val b = Node(1_000)
        a.writer.write { upsert("habit", habit("h1", "Чтение")) }
        syncPair(a, b)
        a.now = 2_000
        a.writer.write { softDelete("habit", "h1") }
        syncPair(a, b)
        assertEquals(null, b.habitName("h1"))
    }

    @Test
    fun repeatedApplyIsIdempotent() {
        val a = Node(1_000)
        val b = Node(1_000)
        a.writer.write { upsert("habit", habit("h1", "Чтение")) }
        val changes = a.engine.changesFor(emptyMap(), 100)
        val first = b.engine.apply(changes)
        val second = b.engine.apply(changes)
        assertEquals(1, first.applied)
        assertEquals(0, second.applied)
        assertEquals(1, second.skippedDuplicate)
    }

    @Test
    fun compactionKeepsLatestAndVector() {
        val a = Node(1_000)
        repeat(5) { i ->
            a.now = 1_000L + i
            a.writer.write { upsert("habit", habit("h1", "v$i")) }
        }
        val vectorBefore = a.engine.localVector()
        assertTrue(a.engine.compact() > 0)
        assertEquals(vectorBefore, a.engine.localVector())
        val b = Node(1_000)
        syncPair(a, b)
        assertEquals("v4", b.habitName("h1"))
    }
}
