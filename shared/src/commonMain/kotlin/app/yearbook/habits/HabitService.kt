package app.yearbook.habits

import app.yearbook.core.Ids
import app.yearbook.domain.HabitCategory
import app.yearbook.domain.HabitUnit
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncSchema
import app.yearbook.sync.SyncWriter

data class RunningTimer(val sessionId: String, val habitId: String, val habitName: String, val startedAt: Long, val colorArgb: Long)

/**
 * Ручной трекер. Таймер — строка activity_session без ended_at: состояние в БД, а не в памяти,
 * поэтому закрытие окна, убийство процесса или перезагрузка его не сбрасывают, а после синхронизации
 * таймер, запущенный на телефоне, виден и останавливается на ПК. Пауза = завершение отрезка
 * и новый отрезок при продолжении.
 */
class HabitService(private val sql: SqlPort, private val ingest: Ingest, private val nowMs: () -> Long) {

    private val writer: SyncWriter get() = ingest.writerForCollectors

    fun createHabit(name: String, category: HabitCategory, unit: HabitUnit, colorArgb: Long, icon: String, weeklyTarget: Double? = null): String {
        val id = Ids.v7(nowMs())
        writer.write {
            upsert(
                "habit",
                mapOf(
                    "id" to id, "name" to name.trim(), "category" to category.name, "unit" to unit.name, "color_argb" to colorArgb,
                    "icon" to icon, "weekly_target" to weeklyTarget,
                ),
            )
        }
        return id
    }

    fun archiveHabit(habitId: String, archived: Boolean) {
        val row = SyncWriter.readRow(sql, SyncSchema.table("habit")!!, habitId) ?: return
        writer.write { upsert("habit", LinkedHashMap(row).apply { put("is_archived", archived) }) }
    }

    fun runningTimers(): List<RunningTimer> = sql.query(
        "SELECT s.id, h.id, h.name, s.started_at, h.color_argb FROM activity_session s JOIN habit h ON h.id = s.habit_id " +
            "WHERE s.kind = 'HABIT' AND s.ended_at IS NULL AND s.is_deleted = 0 ORDER BY s.started_at",
    ) { RunningTimer(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.long(3)!!, it.long(4)!!) }

    /** Запуск таймера; если для привычки таймер уже идёт (в т. ч. с другого устройства) — возвращает его. */
    fun start(habitId: String, note: String? = null): String {
        sql.queryOne(
            "SELECT id FROM activity_session WHERE habit_id = ? AND ended_at IS NULL AND is_deleted = 0",
            listOf(habitId),
        ) { it.string(0) }?.let { return it }
        val id = ingest.openSession(SessionKind.HABIT, SessionSource.TIMER, nowMs(), habitId = habitId)
        if (note != null) setNote(id, note)
        return id
    }

    fun stop(sessionId: String, quantity: Double? = null) {
        ingest.closeSession(sessionId, nowMs(), null)
        if (quantity != null) patch(sessionId) { put("quantity", quantity) }
    }

    fun stopAll() = runningTimers().forEach { stop(it.sessionId) }

    /** Ручной ввод задним числом. */
    fun addManual(habitId: String, startMs: Long, endMs: Long, quantity: Double?, note: String?, tags: List<String>): String {
        require(endMs >= startMs) { "Конец раньше начала" }
        val id = Ids.v7(startMs)
        writer.write {
            upsert(
                "activity_session",
                mapOf(
                    "id" to id, "kind" to "HABIT", "source" to SessionSource.MANUAL.name, "habit_id" to habitId,
                    "started_at" to startMs, "ended_at" to endMs, "utc_offset_min" to ingest.utcOffset(startMs),
                    "quantity" to quantity, "note" to note?.takeIf { it.isNotBlank() },
                ),
            )
            for (t in tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()) {
                val tagId = Ids.tag(t)
                upsert("tag", mapOf("id" to tagId, "name" to t))
                upsert("session_tag", mapOf("id" to Ids.link("session-tag", id, tagId), "session_id" to id, "tag_id" to tagId))
            }
        }
        return id
    }

    fun setNote(sessionId: String, note: String?) = patch(sessionId) { put("note", note?.takeIf { it.isNotBlank() }) }

    fun deleteSession(sessionId: String) = writer.write { softDelete("activity_session", sessionId) }

    private fun patch(sessionId: String, f: LinkedHashMap<String, Any?>.() -> Unit) {
        val row = SyncWriter.readRow(sql, SyncSchema.table("activity_session")!!, sessionId) ?: return
        writer.write { upsert("activity_session", LinkedHashMap(row).apply(f)) }
    }
}
