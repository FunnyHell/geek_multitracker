package app.yearbook.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import java.util.Properties

actual class DriverFactory(private val dataDir: File) {
    actual fun createDriver(): SqlDriver {
        dataDir.mkdirs()
        val props = Properties().apply {
            setProperty("journal_mode", "WAL")
            setProperty("synchronous", "NORMAL")
            setProperty("busy_timeout", DatabaseFiles.BUSY_TIMEOUT_MS.toString())
            setProperty("temp_store", "MEMORY")
        }
        return JdbcSqliteDriver(
            url = "jdbc:sqlite:${File(dataDir, DatabaseFiles.NAME).absolutePath}",
            properties = props,
            schema = YearbookDatabase.Schema,
        )
    }
}
