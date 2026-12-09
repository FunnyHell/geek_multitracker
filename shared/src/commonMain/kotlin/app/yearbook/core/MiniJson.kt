package app.yearbook.core

/**
 * Небольшой JSON-парсер для пользовательских конфигов (эквиваленты, пресеты игр):
 * без рефлексии и кодогенерации, одинаково на всех таргетах. Числа — Double, объекты — LinkedHashMap.
 */
object MiniJson {

    fun parse(text: String): Any? = Parser(text).run {
        val v = value()
        skipWs()
        if (pos != text.length) fail("лишние символы")
        v
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(v: Any?): Map<String, Any?> = v as? Map<String, Any?> ?: error("Ожидался объект JSON")

    @Suppress("UNCHECKED_CAST")
    fun arr(v: Any?): List<Any?> = v as? List<Any?> ?: error("Ожидался массив JSON")

    private class Parser(val s: String) {
        var pos = 0

        fun fail(msg: String): Nothing = throw IllegalArgumentException("JSON: $msg на позиции $pos")

        fun skipWs() { while (pos < s.length && s[pos].isWhitespace()) pos++ }

        fun value(): Any? {
            skipWs()
            if (pos >= s.length) fail("неожиданный конец")
            return when (val c = s[pos]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c.isDigit()) num() else fail("неожиданный символ '$c'")
            }
        }

        fun literal(word: String, v: Any?): Any? {
            if (!s.startsWith(word, pos)) fail("ожидалось $word")
            pos += word.length
            return v
        }

        fun obj(): Map<String, Any?> {
            pos++
            val m = LinkedHashMap<String, Any?>()
            skipWs()
            if (s.getOrNull(pos) == '}') { pos++; return m }
            while (true) {
                skipWs()
                if (s.getOrNull(pos) != '"') fail("ожидался ключ")
                val k = str()
                skipWs()
                if (s.getOrNull(pos) != ':') fail("ожидалось ':'")
                pos++
                m[k] = value()
                skipWs()
                when (s.getOrNull(pos)) {
                    ',' -> pos++
                    '}' -> { pos++; return m }
                    else -> fail("ожидалось ',' или '}'")
                }
            }
        }

        fun arr(): List<Any?> {
            pos++
            val l = ArrayList<Any?>()
            skipWs()
            if (s.getOrNull(pos) == ']') { pos++; return l }
            while (true) {
                l += value()
                skipWs()
                when (s.getOrNull(pos)) {
                    ',' -> pos++
                    ']' -> { pos++; return l }
                    else -> fail("ожидалось ',' или ']'")
                }
            }
        }

        fun str(): String {
            pos++
            val sb = StringBuilder()
            while (true) {
                if (pos >= s.length) fail("незакрытая строка")
                when (val c = s[pos++]) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        when (val e = s.getOrNull(pos++) ?: fail("обрыв escape")) {
                            'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                            'b' -> sb.append('\b'); 'f' -> sb.append('\u000C')
                            'u' -> { sb.append(s.substring(pos, pos + 4).toInt(16).toChar()); pos += 4 }
                            else -> sb.append(e)
                        }
                    }
                    else -> sb.append(c)
                }
            }
        }

        fun num(): Double {
            val start = pos
            while (pos < s.length && (s[pos].isDigit() || s[pos] in "+-.eE")) pos++
            return s.substring(start, pos).toDoubleOrNull() ?: fail("неверное число")
        }
    }
}
