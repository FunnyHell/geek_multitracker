package app.yearbook.db

import app.cash.sqldelight.EnumColumnAdapter
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.yearbook.sql.SqlPort
import app.yearbook.sql.SqlRow
import app.yearbook.sync.LocalKeys
import app.yearbook.sync.SyncSchema
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.concurrent.Volatile
import kotlin.coroutines.coroutineContext

/** Платформенное создание драйвера: Android, JVM (sqlite-jdbc), Kotlin/Native (статический SQLite). */
expect class DriverFactory {
    /** Каталог данных приложения; БД — `<dir>/yearbook.db`. */
    fun createDriver(): SqlDriver
}

fun createDatabase(driver: SqlDriver): YearbookDatabase = YearbookDatabase(
    driver = driver,
    integration_accountAdapter = Integration_account.Adapter(providerAdapter = EnumColumnAdapter()),
    gameAdapter = Game.Adapter(platformAdapter = EnumColumnAdapter()),
    game_ruleAdapter = Game_rule.Adapter(match_kindAdapter = EnumColumnAdapter(), platformAdapter = EnumColumnAdapter()),
    activity_sessionAdapter = Activity_session.Adapter(kindAdapter = EnumColumnAdapter(), sourceAdapter = EnumColumnAdapter()),
    spotify_playAdapter = Spotify_play.Adapter(sourceAdapter = EnumColumnAdapter()),
    mal_progress_observationAdapter = Mal_progress_observation.Adapter(statusAdapter = EnumColumnAdapter()),
)

/** SqlPort поверх драйвера SQLDelight: транзакции общие с типизированными запросами. */
class SqlDelightPort(private val driver: SqlDriver, private val transacter: Transacter) : SqlPort {

    /** В текущей транзакции писали в журнал изменений. */
    @Volatile
    private var logChanged = false

    override fun execute(sql: String, args: List<Any?>): Long {
        if (sql.startsWith("INSERT") && "INTO change_log" in sql) logChanged = true
        return driver.execute(null, sql, args.size) { bindAll(args) }.value
    }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (SqlRow) -> T): List<T> =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                val row = CursorRow(cursor)
                val out = ArrayList<T>()
                while (cursor.next().value) out += mapper(row)
                QueryResult.Value(out)
            },
            parameters = args.size,
        ) { bindAll(args) }.value

    /**
     * SQLDelight не знает, какие таблицы меняют запросы этого порта, поэтому о новых данных сообщаем сами: запись
     * в change_log есть у любой записи в синхронизируемые таблицы. На Android сбор, синхронизация и окно живут
     * в одном процессе, и без этого экраны не видели бы новых данных до перезапуска.
     */
    override fun <T> transaction(block: () -> T): T = transacter.transactionWithResult {
        afterCommit {
            if (logChanged) { logChanged = false; driver.notifyListeners("change_log") }
        }
        block()
    }

    private fun SqlPreparedStatement.bindAll(args: List<Any?>) {
        args.forEachIndexed { i, v ->
            when (v) {
                null -> bindString(i, null)
                is Long -> bindLong(i, v)
                is Int -> bindLong(i, v.toLong())
                is Boolean -> bindBoolean(i, v)
                is Double -> bindDouble(i, v)
                is String -> bindString(i, v)
                is ByteArray -> bindBytes(i, v)
                is Enum<*> -> bindString(i, v.name)
                else -> error("Неподдерживаемый параметр ${v::class}")
            }
        }
    }

    private class CursorRow(private val c: SqlCursor) : SqlRow {
        override fun long(index: Int): Long? = c.getLong(index)
        override fun double(index: Int): Double? = c.getDouble(index)
        override fun string(index: Int): String? = c.getString(index)
        override fun bytes(index: Int): ByteArray? = c.getBytes(index)
    }
}

/**
 * UI и демон — разные процессы над одной БД. Слушатели Flow SQLDelight видят только свои записи,
 * поэтому раз в [periodMs] сверяем отметки журнала в local_state: счётчик своих изменений, последний HLC и место,
 * до которого дочитан сервер, — они сдвигаются с любой записью в синхронизируемые таблицы.
 * `PRAGMA data_version` не годится: драйвер на ПК открывает соединение на каждый запрос, а оно сравнимо
 * только внутри одного соединения. Пульс идущей сессии отметок не меняет — лишних пересчётов нет.
 */
class CrossProcessChangeWatcher(private val port: SqlPort, private val driver: SqlDriver, private val periodMs: Long = 1_000) {
    private val allTables: Array<String> =
        (SyncSchema.tables.map { it.name } + listOf("change_log", "local_state", "sync_peer", "credential", "metadata_cache", "session_heartbeat"))
            .toTypedArray()

    suspend fun run() {
        var last = version()
        while (coroutineContext.isActive) {
            delay(periodMs)
            val current = version()
            if (current != last) {
                last = current
                driver.notifyListeners(*allTables)
            }
        }
    }

    private fun version(): List<String?> = port.query(
        "SELECT value FROM local_state WHERE key IN (?, ?) OR (key >= ? AND key < ?) ORDER BY key",
        listOf(LocalKeys.LAST_HLC, LocalKeys.NEXT_SEQ, "${LocalKeys.RELAY_PULLED}:", "${LocalKeys.RELAY_PULLED};"),
    ) { it.string(0) }
}

/** Пути и имя файла БД. */
object DatabaseFiles {
    const val NAME = "yearbook.db"
    const val BUSY_TIMEOUT_MS = 5_000
}
