package app.yearbook.sync

import app.yearbook.core.Hlc
import app.yearbook.sql.SqlPort

/** Вектор версий: для каждого устройства-источника — максимальный известный origin_seq. */
typealias VersionVector = Map<String, Long>

class ApplyResult(val applied: Int, val skippedDuplicate: Int, val staleIgnored: Int, val failed: List<String>)

/**
 * Обмен изменениями, не зависящий от транспорта (LAN WebSocket, relay, тесты в памяти).
 *
 * Применение входящего батча:
 *  - всё в одной транзакции, изменения сортируются по HLC (причинный порядок);
 *    FK в соединениях намеренно не включены: ребёнок может прийти раньше родителя (компактизация,
 *    границы батчей), запросы аналитики используют JOIN и временно не видят «сирот»;
 *  - запись журнала сохраняется всегда (транзитивная пересылка третьим устройствам);
 *  - строка обновляется, только если входящий HLC новее (LWW);
 *  - ошибка одной строки (например, нарушение UNIQUE у старой версии клиента) изолирована SAVEPOINT'ом
 *    и не ломает остальной батч.
 */
class SyncEngine(
    private val sql: SqlPort,
    private val hlc: Hlc,
    private val nowMs: () -> Long,
) {

    fun localVector(): VersionVector =
        sql.query("SELECT origin_device_id, MAX(origin_seq) FROM change_log GROUP BY origin_device_id") {
            it.string(0)!! to it.long(1)!!
        }.toMap()

    /**
     * Изменения, которых нет у пира, не больше [limit].
     * K-way слияние источников по HLC: внутри каждого источника строго по seq (иначе вектор пира
     * перепрыгнет пропущенную запись), между источниками — причинный порядок, родители раньше детей.
     */
    fun changesFor(peer: VersionVector, limit: Int): List<Change> {
        val queues = localVector().mapNotNull { (origin, maxSeq) ->
            val after = peer[origin] ?: 0L
            if (after >= maxSeq) null
            else ArrayDeque(
                sql.query(
                    "SELECT origin_device_id, origin_seq, hlc, entity, entity_id, payload FROM change_log " +
                        "WHERE origin_device_id = ? AND origin_seq > ? ORDER BY origin_seq LIMIT ?",
                    listOf(origin, after, limit.toLong()),
                ) { Change(it.string(0)!!, it.long(1)!!, it.long(2)!!, it.string(3)!!, it.string(4)!!, it.bytes(5)!!) },
            )
        }.filter { it.isNotEmpty() }.toMutableList()
        val result = ArrayList<Change>(minOf(limit, queues.sumOf { it.size }))
        while (result.size < limit && queues.isNotEmpty()) {
            val next = queues.minBy { it.first().hlc }
            result += next.removeFirst()
            if (next.isEmpty()) queues.remove(next)
        }
        return result
    }

    fun apply(changes: List<Change>): ApplyResult {
        if (changes.isEmpty()) return ApplyResult(0, 0, 0, emptyList())
        var applied = 0
        var duplicate = 0
        var stale = 0
        val failed = ArrayList<String>()
        var maxHlc = 0L
        sql.transaction {
            for (c in changes.sortedWith(compareBy({ it.hlc }, { it.originDeviceId }, { it.originSeq }))) {
                val inserted = sql.execute(
                    "INSERT OR IGNORE INTO change_log(origin_device_id, origin_seq, hlc, entity, entity_id, payload, received_at) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    listOf(c.originDeviceId, c.originSeq, c.hlc, c.entity, c.entityId, c.payload, nowMs()),
                )
                if (inserted == 0L) { duplicate++; continue }
                hlc.observe(c.hlc)
                maxHlc = maxOf(maxHlc, c.hlc)
                val table = SyncSchema.table(c.entity)
                if (table == null) { stale++; continue }
                sql.execute("SAVEPOINT apply_row")
                try {
                    if (upsertIfNewer(table, RowCodec.decode(c.payload))) applied++ else stale++
                    sql.execute("RELEASE apply_row")
                } catch (e: Exception) {
                    sql.execute("ROLLBACK TO apply_row")
                    sql.execute("RELEASE apply_row")
                    failed += "${c.entity}/${c.entityId}: ${e.message}"
                }
            }
            if (maxHlc > 0) SequenceAllocator.raiseLastHlc(sql, maxHlc)
        }
        return ApplyResult(applied, duplicate, stale, failed)
    }

    /**
     * Строки таблицы, которые пришли до обновления приложения: старая версия её не знала и только сохранила изменения
     * в журнале. После обновления их надо применить, иначе они потеряются (сосед второй раз не пришлёт).
     */
    fun replayMissing(tableName: String) {
        val table = requireNotNull(SyncSchema.table(tableName))
        val rows = sql.query(
            "SELECT payload FROM change_log WHERE entity = ? AND entity_id NOT IN (SELECT id FROM $tableName) ORDER BY hlc", listOf(tableName),
        ) { it.bytes(0)!! }
        if (rows.isNotEmpty()) sql.transaction { rows.forEach { upsertIfNewer(table, RowCodec.decode(it)) } }
    }

    private fun upsertIfNewer(table: SyncTable, incoming: Map<String, Any?>): Boolean {
        val cols = table.columnNames.filter { it in incoming }
        require("id" in cols && "updated_at" in cols) { "В payload нет служебных колонок" }
        val updates = cols.filter { it != "id" }
        val changed = sql.execute(
            "INSERT INTO ${table.name}(${cols.joinToString()}) VALUES (${cols.joinToString { "?" }}) " +
                "ON CONFLICT(id) DO UPDATE SET ${updates.joinToString { "$it = excluded.$it" }} " +
                "WHERE excluded.updated_at > ${table.name}.updated_at",
            cols.map { incoming[it] },
        )
        return changed > 0
    }

    /**
     * Удаляет записи журнала, перекрытые более новым изменением той же сущности.
     * Безопасно для протокола: пир, не получивший старую запись, получит новую, а LWW выбрал бы её же.
     * Максимальный seq каждого источника сохраняется, чтобы вектор версий не откатывался.
     */
    fun compact(): Long = sql.transaction {
        sql.execute(
            "DELETE FROM change_log WHERE EXISTS (" +
                "SELECT 1 FROM change_log newer WHERE newer.entity = change_log.entity " +
                "AND newer.entity_id = change_log.entity_id AND newer.hlc > change_log.hlc) " +
                "AND origin_seq < (SELECT MAX(origin_seq) FROM change_log m " +
                "WHERE m.origin_device_id = change_log.origin_device_id)",
        )
    }
}
