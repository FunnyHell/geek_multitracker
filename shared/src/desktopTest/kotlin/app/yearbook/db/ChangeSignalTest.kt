package app.yearbook.db

import app.cash.sqldelight.Query
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncEngine
import app.yearbook.sync.SyncWriter
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/** Окно в том же процессе, что и сбор (Android), узнаёт о новых данных без перезапуска. */
class ChangeSignalTest {
    private class Device {
        val driver = DriverFactory(Files.createTempDirectory("yb").toFile()).createDriver()
        val sql = SqlDelightPort(driver, createDatabase(driver))
        val identity = DeviceIdentity.load(sql) { 1_000L }
        val writer = SyncWriter(sql, identity) { 1_000L }
        val engine = SyncEngine(sql, identity.hlc) { 1_000L }
        var signals = 0
        init { driver.addListener("change_log", listener = Query.Listener { signals++ }) }
    }

    @Test
    fun writesAndIncomingSyncNotifyOnce() {
        val pc = Device()
        pc.writer.write { for (i in 1..3) upsert("genre", mapOf("id" to "g$i", "domain" to "GAME", "name" to "Жанр $i")) }
        assertEquals(1, pc.signals, "одна транзакция — один сигнал")

        val phone = Device()
        phone.engine.apply(pc.engine.changesFor(emptyMap(), 100))
        assertEquals(1, phone.signals, "пришло с другого устройства")
        phone.engine.apply(pc.engine.changesFor(emptyMap(), 0))
        assertEquals(1, phone.signals, "нечего применять — нет сигнала")
    }
}
