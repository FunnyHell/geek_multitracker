package app.yearbook.db

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.JournalMode
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

actual class DriverFactory(private val dataDir: String) {
    actual fun createDriver(): SqlDriver {
        // SQLite не создаёт каталоги: при первом запуске каталога данных ещё нет.
        SystemFileSystem.createDirectories(Path(dataDir))
        return NativeSqliteDriver(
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
    )}
}
