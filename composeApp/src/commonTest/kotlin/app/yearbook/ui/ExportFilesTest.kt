package app.yearbook.ui

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ExportFilesTest {
    private fun zip(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> files.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.encodeToByteArray()); z.closeEntry() } }
    }.toByteArray().inputStream()

    @Test
    fun onlyListeningHistoryIsTakenFromTheArchive() {
        val files = zip("Spotify Account Data/Payments.json" to "{}", "Spotify Account Data/StreamingHistory_music_0.json" to "[1]", "x/Streaming_History_Audio_2024_1.json" to "[2]", "x/Streaming_History_Video_2024.json" to "[3]")
        assertEquals(listOf("[1]", "[2]"), ExportFiles.read("my_spotify_data.ZIP", files))
        assertEquals(listOf("[]"), ExportFiles.read("StreamingHistory0.json", "[]".byteInputStream()))
        assertFailsWith<IllegalStateException> { ExportFiles.read("a.zip", zip("readme.txt" to "")) }
    }
}
