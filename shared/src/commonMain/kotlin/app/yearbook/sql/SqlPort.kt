package app.yearbook.sql

/**
 * Узкий интерфейс к SQLite для кода, которому нужен динамический SQL: синхронизация
 * (обобщённый upsert по реестру таблиц) и аналитика (запросы с переменной группировкой).
 * Типизированные CRUD-запросы UI и коллекторов идут через сгенерированный SQLDelight.
 * В приложении реализуется поверх SqlDriver ([SqlDelightPort]), в тестах — поверх JDBC.
 */
interface SqlPort {
    fun execute(sql: String, args: List<Any?> = emptyList()): Long

    fun <T> query(sql: String, args: List<Any?> = emptyList(), mapper: (SqlRow) -> T): List<T>

    /**
     * Транзакция на запись. Первая операция внутри блока обязана быть записью (см. [SequenceAllocator]):
     * в WAL отложенная транзакция, начавшаяся с чтения, при конкурирующем писателе из другого процесса
     * получает SQLITE_BUSY_SNAPSHOT без ожидания busy_timeout.
     */
    fun <T> transaction(block: () -> T): T
}

interface SqlRow {
    fun long(index: Int): Long?
    fun double(index: Int): Double?
    fun string(index: Int): String?
    fun bytes(index: Int): ByteArray?
}

fun <T> SqlPort.queryOne(sql: String, args: List<Any?> = emptyList(), mapper: (SqlRow) -> T): T? =
    query(sql, args, mapper).firstOrNull()
