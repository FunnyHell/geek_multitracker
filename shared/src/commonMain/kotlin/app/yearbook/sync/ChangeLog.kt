package app.yearbook.sync

import app.yearbook.core.Hlc
import app.yearbook.core.Ids
import app.yearbook.sql.SqlPort
import app.yearbook.sql.SqlRow
import app.yearbook.sql.queryOne

/** Запись журнала изменений — единица обмена при синхронизации. */
class Change(
    val originDeviceId: String,
    val originSeq: Long,
    val hlc: Long,
    val entity: String,
    val entityId: String,
    val payload: ByteArray,
)

/** Ключи local_state. */
object LocalKeys {
    const val DEVICE_ID = "device_id"
    const val NEXT_SEQ = "next_seq"
    const val LAST_HLC = "last_hlc"

    /** До какого блоба дочитан сервер; к ключу добавляется пространство: `relay_pulled_blob:<id>`. */
    const val RELAY_PULLED = "relay_pulled_blob"
}

/**
 * Идентичность устройства: создаётся один раз при первом запуске и хранится в local_state.
 * Возвращает HLC, проинициализированный максимумом из журнала, — после переустановки часов
 * новые изменения всё равно окажутся позже уже записанных.
 */
class DeviceIdentity private constructor(val deviceId: String, val hlc: Hlc) {
    companion object {
        fun load(sql: SqlPort, nowMs: () -> Long): DeviceIdentity = sql.transaction {
            sql.execute(
                "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO NOTHING",
                listOf(LocalKeys.NEXT_SEQ, "1"),
            )
            sql.execute(
                "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO NOTHING",
                listOf(LocalKeys.DEVICE_ID, Ids.v7(nowMs())),
            )
            val id = sql.queryOne("SELECT value FROM local_state WHERE key = ?", listOf(LocalKeys.DEVICE_ID)) {
                it.string(0)
            }!!
            val maxHlc = sql.queryOne("SELECT MAX(hlc) FROM change_log") { it.long(0) } ?: 0L
            DeviceIdentity(id, Hlc(nowMs, maxHlc))
        }
    }
}

/**
 * Единственный путь записи в синхронизируемые таблицы.
 *
 * Внутри [write] код делает обычные типизированные вставки/обновления (SQLDelight или SQL),
 * проставляя `updated_at = stamp.hlc`, и отмечает затронутые строки через [WriteScope.touched].
 * В конце той же транзакции каждая отмеченная строка читается целиком и попадает в change_log.
 */
class SyncWriter(
    private val sql: SqlPort,
    private val identity: DeviceIdentity,
    private val nowMs: () -> Long,
) {
    val deviceId: String get() = identity.deviceId

    class Stamp(val hlc: Long, val nowMs: Long, val deviceId: String)

    inner class WriteScope internal constructor(val stamp: Stamp) {
        internal val touched = LinkedHashSet<Pair<String, String>>()

        fun touched(table: String, id: String) {
            require(SyncSchema.table(table) != null) { "Таблица $table не синхронизируемая" }
            touched += table to id
        }

        /** Обобщённый upsert строки по реестру схемы, для кода без сгенерированных запросов. */
        fun upsert(table: String, values: Map<String, Any?>) {
            val t = SyncSchema.table(table) ?: error("Таблица $table не синхронизируемая")
            val row = LinkedHashMap<String, Any?>()
            row["id"] = values["id"] ?: error("Нет id")
            row["device_id"] = values["device_id"] ?: stamp.deviceId
            row["created_at"] = values["created_at"] ?: stamp.nowMs
            row["updated_at"] = stamp.hlc
            row["is_deleted"] = values["is_deleted"] ?: 0L
            for ((k, v) in values) if (k !in row) {
                require(t.column(k) != null) { "Нет колонки $table.$k" }
                row[k] = v
            }
            val cols = row.keys.toList()
            val updates = cols.filter { it != "id" && it != "created_at" && it != "device_id" }
            sql.execute(
                "INSERT INTO $table(${cols.joinToString()}) VALUES (${cols.joinToString { "?" }}) " +
                    "ON CONFLICT(id) DO UPDATE SET ${updates.joinToString { "$it = excluded.$it" }}",
                row.values.map(::normalize),
            )
            touched(table, row["id"] as String)
        }

        /** Soft delete: строка остаётся tombstone'ом, чтобы удаление дошло до других устройств. */
        fun softDelete(table: String, id: String) {
            sql.execute("UPDATE $table SET is_deleted = 1, updated_at = ? WHERE id = ?", listOf(stamp.hlc, id))
            touched(table, id)
        }
    }

    fun <T> write(block: WriteScope.() -> T): T = sql.transaction {
        // Первая операция транзакции — запись: сразу берём блокировку на запись (см. SqlPort.transaction).
        val seqStart = SequenceAllocator.reserveFirst(sql)
        // Другой процесс этого же устройства мог писать позже нас: подтягиваем его HLC.
        identity.hlc.observe(SequenceAllocator.lastHlc(sql))
        val stamp = Stamp(identity.hlc.now(), nowMs(), identity.deviceId)
        val scope = WriteScope(stamp)
        val result = scope.block()
        var seq = seqStart
        for ((table, id) in scope.touched) {
            val row = readRow(sql, SyncSchema.table(table)!!, id) ?: continue
            sql.execute(
                "INSERT INTO change_log(origin_device_id, origin_seq, hlc, entity, entity_id, payload, received_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?)",
                listOf(identity.deviceId, seq, row["updated_at"], table, id, RowCodec.encode(row), stamp.nowMs),
            )
            seq++
        }
        SequenceAllocator.commitNext(sql, seq, stamp.hlc)
        result
    }

    companion object {
        internal fun normalize(v: Any?): Any? = when (v) {
            is Boolean -> if (v) 1L else 0L
            is Int -> v.toLong()
            is Enum<*> -> v.name
            else -> v
        }

        fun readRow(sql: SqlPort, table: SyncTable, id: String): LinkedHashMap<String, Any?>? =
            sql.queryOne("SELECT ${table.columnNames.joinToString()} FROM ${table.name} WHERE id = ?", listOf(id)) { r ->
                LinkedHashMap<String, Any?>().apply {
                    table.columns.forEachIndexed { i, c -> put(c.name, r.read(i, c.type)) }
                }
            }

        internal fun SqlRow.read(i: Int, type: ColumnType): Any? = when (type) {
            ColumnType.INTEGER -> long(i)
            ColumnType.REAL -> double(i)
            ColumnType.TEXT -> string(i)
            ColumnType.BLOB -> bytes(i)
        }
    }
}

/**
 * Счётчик origin_seq в local_state. Резервирование начинается с UPDATE, поэтому транзакция
 * сразу становится пишущей и корректно ждёт busy_timeout, если пишет другой процесс (UI/демон).
 */
internal object SequenceAllocator {
    fun reserveFirst(sql: SqlPort): Long {
        sql.execute(
            "UPDATE local_state SET value = value WHERE key = ?",
            listOf(LocalKeys.NEXT_SEQ),
        )
        return sql.queryOne("SELECT CAST(value AS INTEGER) FROM local_state WHERE key = ?", listOf(LocalKeys.NEXT_SEQ)) {
            it.long(0)
        } ?: error("local_state не инициализирован: вызовите DeviceIdentity.load")
    }

    fun lastHlc(sql: SqlPort): Long =
        sql.queryOne("SELECT CAST(value AS INTEGER) FROM local_state WHERE key = ?", listOf(LocalKeys.LAST_HLC)) {
            it.long(0)
        } ?: 0L

    fun commitNext(sql: SqlPort, next: Long, hlc: Long) {
        sql.execute("UPDATE local_state SET value = ? WHERE key = ?", listOf(next.toString(), LocalKeys.NEXT_SEQ))
        raiseLastHlc(sql, hlc)
    }

    fun raiseLastHlc(sql: SqlPort, hlc: Long) {
        sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value " +
                "WHERE CAST(excluded.value AS INTEGER) > CAST(local_state.value AS INTEGER)",
            listOf(LocalKeys.LAST_HLC, hlc.toString()),
        )
    }
}
