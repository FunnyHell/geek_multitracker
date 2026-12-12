package app.yearbook.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Регулярки Android строже, чем на JVM: одиночная `}` — ошибка, и приложение падает при запуске.
 * Тесты ядра идут на JVM и этого не видят, поэтому проверяем сами исходники.
 */
class AndroidRegexTest {
    private val literal = Regex("Regex\\((?:\"\"\"(.*?)\"\"\"(?!\")|\"((?:[^\"\\\\]|\\\\.)*)\")", RegexOption.DOT_MATCHES_ALL)

    /** Есть ли `}`, которая не закрывает квантификатор `{2,3}`, класс `\p{L}` и не экранирована. */
    private fun hasBareBrace(p: String): Boolean {
        var i = 0
        var inSet = false
        while (i < p.length) {
            when (p[i]) {
                '\\' -> if (p.getOrNull(i + 1) in setOf('p', 'P') && p.getOrNull(i + 2) == '{') { i = p.indexOf('}', i) } else i++
                '[' -> inSet = true
                ']' -> inSet = false
                '{' -> if (!inSet) { val end = p.indexOf('}', i); if (end < 0) return true; i = end }
                '}' -> if (!inSet) return true
            }
            i++
        }
        return false
    }

    @Test
    fun noBareClosingBraceInSources() {
        assertTrue(hasBareBrace("""\{([a-z]+)}"""), "проверка ловит сам дефект")
        assertTrue(!hasBareBrace("""\{([^}]*)\}\d{2}\p{L}"""))
        val files = listOf("src/commonMain", "../composeApp/src/commonMain", "../androidApp/src/main")
            .flatMap { File(it).walkTopDown().filter { f -> f.extension == "kt" } }
        assertTrue(files.size > 50, "исходники найдены: ${files.size}")
        val bad = files.flatMap { f ->
            literal.findAll(f.readText()).mapNotNull { m ->
                val p = m.groups[1]?.value ?: m.groups[2]!!.value.replace(Regex("""\\(.)"""), "$1")
                if (hasBareBrace(p)) "${f.name}: $p" else null
            }
        }
        assertEquals(emptyList(), bad)
    }
}
