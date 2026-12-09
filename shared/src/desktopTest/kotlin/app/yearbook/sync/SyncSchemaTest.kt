package app.yearbook.sync

import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Реестр SyncSchema обязан совпадать со схемой из .sq: иначе часть колонок не будет синхронизироваться. */
class SyncSchemaTest {

    @Test
    fun registryMatchesDatabaseSchema() {
        JdbcSqlPort.withSchema().use { sql ->
            val tables = sql.query("SELECT name FROM sqlite_master WHERE type = 'table'") { it.string(0)!! }
            val syncable = tables.filter { t ->
                val cols = sql.query("PRAGMA table_info($t)") { it.string(1)!! }
                cols.containsAll(SyncSchema.SERVICE_COLUMNS)
            }.toSet()
            assertEquals(syncable, SyncSchema.tables.map { it.name }.toSet())
            for (t in SyncSchema.tables) {
                val actual = sql.query("PRAGMA table_info(${t.name})") { it.string(1)!! to it.string(2)!! }
                assertEquals(actual.map { it.first }, t.columnNames, "Колонки ${t.name}")
                assertEquals(actual.map { it.second }, t.columns.map { it.type.name }, "Типы ${t.name}")
            }
        }
    }

    @Test
    fun tablesAreOrderedParentsFirst() {
        JdbcSqlPort.withSchema().use { sql ->
            val order = SyncSchema.tables.mapIndexed { i, t -> t.name to i }.toMap()
            for (t in SyncSchema.tables) {
                val parents = sql.query("PRAGMA foreign_key_list(${t.name})") { it.string(2)!! }
                for (p in parents) if (p != t.name && p in order) {
                    assertTrue(order.getValue(p) < order.getValue(t.name), "${t.name} должна идти после $p")
                }
            }
        }
    }
}
