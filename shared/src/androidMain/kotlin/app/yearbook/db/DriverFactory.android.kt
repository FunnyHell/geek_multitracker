package app.yearbook.db

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver

actual class DriverFactory(private val context: Context) {
    actual fun createDriver(): SqlDriver = AndroidSqliteDriver(
        schema = YearbookDatabase.Schema,
        context = context,
        name = DatabaseFiles.NAME,
        callback = object : AndroidSqliteDriver.Callback(YearbookDatabase.Schema) {
            override fun onConfigure(db: SupportSQLiteDatabase) {
                db.enableWriteAheadLogging()
                db.query("PRAGMA synchronous = NORMAL").close()
                db.query("PRAGMA temp_store = MEMORY").close()
            }
        },
    )
}
