package app.yearbook.sync

import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LeaseManagerTest {

    private class Node(priority: Long) {
        var now = 0L
        val sql = JdbcSqlPort.withSchema()
        val identity = DeviceIdentity.load(sql) { now }
        val writer = SyncWriter(sql, identity) { now }
        val engine = SyncEngine(sql, identity.hlc) { now }
        val leases = LeaseManager(sql, writer) { now }

        init { DeviceRegistry.register(writer, "n", "test", "desktop", priority, 0) }
    }

    private fun sync(a: Node, b: Node) {
        b.engine.apply(a.engine.changesFor(b.engine.localVector(), 10_000))
        a.engine.apply(b.engine.changesFor(a.engine.localVector(), 10_000))
    }

    @Test
    fun holderKeepsLeaseAndOthersWait() {
        val pc = Node(DeviceRegistry.PRIORITY_DESKTOP)
        val phone = Node(DeviceRegistry.PRIORITY_PHONE)
        sync(pc, phone)
        assertTrue(pc.leases.tryAcquire("steam:1"))
        sync(pc, phone)
        phone.now = 60_000
        assertFalse(phone.leases.tryAcquire("steam:1"))
        pc.now = 60_000
        assertTrue(pc.leases.tryAcquire("steam:1"))
    }

    @Test
    fun lowerPriorityDeviceWaitsExtraTtlAfterExpiry() {
        val pc = Node(DeviceRegistry.PRIORITY_DESKTOP)
        val phone = Node(DeviceRegistry.PRIORITY_PHONE)
        sync(pc, phone)
        pc.leases.tryAcquire("mal:me")
        sync(pc, phone)
        val ttl = LeaseManager.DEFAULT_TTL_MS
        phone.now = ttl + 1
        assertFalse(phone.leases.tryAcquire("mal:me"))
        phone.now = 2 * ttl + 1
        assertTrue(phone.leases.tryAcquire("mal:me"))
        assertEquals(phone.writer.deviceId, phone.leases.current("mal:me")!!.holder)
    }

    @Test
    fun higherPriorityDeviceTakesExpiredLeaseImmediately() {
        val pc = Node(DeviceRegistry.PRIORITY_DESKTOP)
        val phone = Node(DeviceRegistry.PRIORITY_PHONE)
        sync(pc, phone)
        phone.leases.tryAcquire("spotify:me")
        sync(pc, phone)
        pc.now = LeaseManager.DEFAULT_TTL_MS + 1
        assertTrue(pc.leases.tryAcquire("spotify:me"))
    }
}
