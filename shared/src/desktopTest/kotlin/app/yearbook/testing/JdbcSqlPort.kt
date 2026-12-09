package app.yearbook.testing

import app.yearbook.sql.SqlPort
import app.yearbook.sql.SqlRow
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet

/** SqlPort поверх sqlite-jdbc для тестов логики синхронизации и аналитики на настоящем SQLite. */
class JdbcSqlPort(url: String = "jdbc:sqlite::memory:") : SqlPort, AutoCloseable {

    val connection: Connection = DriverManager.getConnection(url)
    private var depth = 0

    override fun execute(sql: String, args: List<Any?>): Long =
        connection.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            if (st.execute()) 0L else st.updateCount.toLong()
        }

    override fun <T> query(sql: String, args: List<Any?>, mapper: (SqlRow) -> T): List<T> =
        connection.prepareStatement(sql).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                val row = ResultSetRow(rs)
                buildList { while (rs.next()) add(mapper(row)) }
            }
        }

    override fun <T> transaction(block: () -> T): T {
        if (depth > 0) {
            depth++
            try { return block() } finally { depth-- }
        }
        connection.autoCommit = false
        depth = 1
        try {
            val result = block()
            connection.commit()
            return result
        } catch (e: Throwable) {
            connection.rollback()
            throw e
        } finally {
            depth = 0
            connection.autoCommit = true
        }
    }

    override fun close() = connection.close()

    private class ResultSetRow(private val rs: ResultSet) : SqlRow {
        override fun long(index: Int): Long? = rs.getLong(index + 1).takeUnless { rs.wasNull() }
        override fun double(index: Int): Double? = rs.getDouble(index + 1).takeUnless { rs.wasNull() }
        override fun string(index: Int): String? = rs.getString(index + 1)
        override fun bytes(index: Int): ByteArray? = rs.getBytes(index + 1)
    }

    companion object {
        /** Создаёт схему из .sq-файлов: только CREATE-операторы, без адаптеров типов SQLDelight. */
        fun withSchema(sqDir: File = defaultSqDir()): JdbcSqlPort = JdbcSqlPort().also { port ->
            ddlFrom(sqDir).forEach { port.execute(it) }
        }

        fun defaultSqDir(): File {
            val prop = System.getProperty("yearbook.sqDir")
            if (prop != null) return File(prop)
            return File("src/commonMain/sqldelight/app/yearbook/db")
        }

        fun ddlFrom(dir: File): List<String> =
            dir.listFiles { f -> f.extension == "sq" }!!.sortedBy { it.name }.flatMap { file ->
                file.readText()
                    .replace(Regex("--[^\\n]*"), "")
                    .replace(Regex("(?m)^import [^\\n]*;\\s*$"), "")
                    .replace(Regex("\\b(INTEGER|TEXT|REAL|BLOB) AS [A-Za-z_.]+"), "$1")
                    .split(";")
                    .map { it.trim() }
                    .filter { it.startsWith("CREATE") }
            }
    }
}
