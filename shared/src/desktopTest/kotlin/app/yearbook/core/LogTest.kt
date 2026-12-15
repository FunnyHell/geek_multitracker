package app.yearbook.core

import app.yearbook.log.Log
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LogTest {
    @Test
    fun secretsAreMasked() {
        val text = Log.clean(
            "GET https://api.example.com/x?code=abc123secret&state=42 failed; Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.payload " +
                "{\"access_token\":\"AQD0abcdefgh\",\"refresh_token\": \"zzzzzzzzzz\"} password=hunter2hunter",
        )
        listOf("abc123secret", "eyJhbGciOiJIUzI1NiJ9", "AQD0abcdefgh", "zzzzzzzzzz", "hunter2hunter").forEach { assertFalse(it in text, "$it в «$text»") }
        assertTrue("https://api.example.com/x?code=…&state=…" in text, text)
        assertEquals("сбор: 12 треков за 340 мс", Log.clean("сбор: 12 треков за 340 мс"))
    }

    @Test
    fun tailMergesFilesByTimeAndKeepsStackTraces() {
        val dir = createTempDirectory()
        File(dir, "ui.log").writeText("2026-12-15 10:00:01.000 I app: окно\n2026-12-15 10:00:03.000 E ui: упало\njava.lang.IllegalStateException: x\n\tat a.b(c.kt:1)\n")
        File(dir, "daemon.log").writeText("2026-12-15 10:00:02.000 I app: демон\n")
        File(dir, "daemon.1.log").writeText("2026-12-15 09:00:00.000 I app: старое\n")
        val lines = Log.tail(dir.path)
        assertEquals(3, lines.size)
        assertTrue(lines[0].startsWith("[ui] 2026-12-15 10:00:01"))
        assertTrue(lines[1].startsWith("[daemon]"))
        assertTrue(lines[2].contains("упало") && lines[2].contains("IllegalStateException") && lines[2].contains("at a.b"), lines[2])
    }

    private fun createTempDirectory() = kotlin.io.path.createTempDirectory("yearbook-log").toFile()
}
