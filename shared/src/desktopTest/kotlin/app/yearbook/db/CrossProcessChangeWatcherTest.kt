package app.yearbook.db

import app.cash.sqldelight.Query
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/** Окно на ПК узнаёт о записях демона: два независимых подключения к одному файлу, как у двух процессов. */
class CrossProcessChangeWatcherTest {
    @Test
    fun windowSeesDaemonWrites() = runBlocking {
        val dir = Files.createTempDirectory("yb").toFile()
        val daemon = DriverFactory(dir).createDriver()
        val daemonSql = SqlDelightPort(daemon, createDatabase(daemon))
        val writer = SyncWriter(daemonSql, DeviceIdentity.load(daemonSql) { 1_000L }) { 1_000L }
        val window = DriverFactory(dir).createDriver()
        val signals = AtomicInteger()
        window.addListener("change_log", listener = Query.Listener { signals.incrementAndGet() })

        val job = launch(Dispatchers.IO) { CrossProcessChangeWatcher(SqlDelightPort(window, createDatabase(window)), window, periodMs = 50).run() }
        delay(400)
        assertEquals(0, signals.get(), "без изменений сигналов нет")
        for (n in 1..2) {
            writer.write { upsert("genre", mapOf("id" to "g$n", "domain" to "MUSIC", "name" to "Жанр $n")) }
            delay(400)
            assertEquals(n, signals.get(), "запись демона — один сигнал")
        }
        job.cancel()
    }
}
