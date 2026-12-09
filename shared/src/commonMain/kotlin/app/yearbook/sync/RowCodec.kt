package app.yearbook.sync

/**
 * Компактный бинарный формат строки таблицы для payload журнала изменений.
 * Без зависимостей и рефлексии — одинаково работает на JVM, Android и Kotlin/Native.
 * Формат: varint(кол-во колонок), далее для каждой: varint(len) + UTF-8 имя, тег типа, значение.
 * Неизвестные получателю колонки игнорируются, отсутствующие остаются по умолчанию — это позволяет
 * синхронизировать устройства с соседними версиями схемы.
 */
object RowCodec {
    private const val T_NULL: Int = 0
    private const val T_LONG: Int = 1
    private const val T_DOUBLE: Int = 2
    private const val T_STRING: Int = 3
    private const val T_BYTES: Int = 4

    fun encode(row: Map<String, Any?>): ByteArray {
        val out = ByteWriter()
        out.varint(row.size.toLong())
        for ((name, value) in row) {
            out.string(name)
            when (value) {
                null -> out.byte(T_NULL)
                is Long -> { out.byte(T_LONG); out.zigzag(value) }
                is Int -> { out.byte(T_LONG); out.zigzag(value.toLong()) }
                is Boolean -> { out.byte(T_LONG); out.zigzag(if (value) 1 else 0) }
                is Double -> { out.byte(T_DOUBLE); out.long64(value.toRawBits()) }
                is String -> { out.byte(T_STRING); out.string(value) }
                is ByteArray -> { out.byte(T_BYTES); out.bytes(value) }
                else -> error("Неподдерживаемый тип ${value::class} в колонке $name")
            }
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): LinkedHashMap<String, Any?> {
        val input = ByteReader(bytes)
        val count = input.varint().toInt()
        val row = LinkedHashMap<String, Any?>(count)
        repeat(count) {
            val name = input.string()
            row[name] = when (val tag = input.byte()) {
                T_NULL -> null
                T_LONG -> input.zigzag()
                T_DOUBLE -> Double.fromBits(input.long64())
                T_STRING -> input.string()
                T_BYTES -> input.bytes()
                else -> error("Повреждённый payload: тег $tag")
            }
        }
        return row
    }
}

class ByteWriter(initial: Int = 256) {
    private var buf = ByteArray(initial)
    private var size = 0

    private fun ensure(extra: Int) {
        if (size + extra > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + extra))
    }

    fun byte(v: Int) { ensure(1); buf[size++] = v.toByte() }

    fun varint(value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { byte(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        byte(v.toInt())
    }

    fun zigzag(v: Long) = varint((v shl 1) xor (v shr 63))

    fun long64(v: Long) { for (i in 7 downTo 0) byte((v ushr (8 * i)).toInt()) }

    fun bytes(v: ByteArray) { varint(v.size.toLong()); raw(v) }

    fun raw(v: ByteArray) { ensure(v.size); v.copyInto(buf, size); size += v.size }

    fun string(v: String) = bytes(v.encodeToByteArray())

    fun toByteArray(): ByteArray = buf.copyOf(size)
}

class ByteReader(private val buf: ByteArray) {
    private var pos = 0

    val remaining: Int get() = buf.size - pos

    fun byte(): Int {
        if (pos >= buf.size) error("Неожиданный конец данных")
        return buf[pos++].toInt() and 0xFF
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = byte()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
            if (shift > 63) error("Слишком длинный varint")
        }
    }

    fun zigzag(): Long { val v = varint(); return (v ushr 1) xor -(v and 1) }

    fun long64(): Long { var v = 0L; repeat(8) { v = (v shl 8) or byte().toLong() }; return v }

    fun bytes(): ByteArray {
        val len = varint().toInt()
        if (len < 0 || len > remaining) error("Неверная длина блока: $len")
        return buf.copyOfRange(pos, pos + len).also { pos += len }
    }

    fun string(): String = bytes().decodeToString()
}
