package app.yearbook.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.JournalMode

actual class DriverFactory(private val dataDir: String) {
    actual fun createDriver(): SqlDriver = NativeSqliteDriver(
        schema = YearbookDatabase.Schema,
        name = DatabaseFiles.NAME,
        onConfiguration = { config ->
            config.copy(
                journalMode = JournalMode.WAL,
                extendedConfig = config.extendedConfig.copy(
                    basePath = dataDir,
                    busyTimeout = DatabaseFiles.BUSY_TIMEOUT_MS,
                    synchronousFlag = co.touchlab.sqliter.SynchronousFlag.NORMAL,
                ),
            )
        },
    )
}
