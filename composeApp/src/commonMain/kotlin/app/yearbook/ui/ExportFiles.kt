package app.yearbook.ui

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Тексты JSON из выбранного файла: сам JSON или архив выгрузки целиком. */
object ExportFiles {
    /** В архиве Spotify лежат и переписка с поддержкой, и платежи: берём только историю прослушиваний. */
    private val HISTORY = Regex("""(?i)(^|/)(StreamingHistory|Streaming_History_Audio|endsong)[^/]*\.json$""")
    private const val MAX_BYTES = 300L * 1024 * 1024

    fun read(name: String, input: InputStream): List<String> {
        if (!name.endsWith(".zip", ignoreCase = true)) return listOf(input.readBytes().decodeToString())
        var left = MAX_BYTES
        val out = ArrayList<String>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !HISTORY.containsMatchIn(e.name)) continue
                // readNBytes появился только в Android 13, поэтому читаем сами — и заодно следим за размером.
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    left -= n
                    check(left >= 0) { "архив слишком большой" }
                    bytes.write(buffer, 0, n)
                }
                out += bytes.toByteArray().decodeToString()
            }
        }
        check(out.isNotEmpty()) { "в архиве нет истории прослушиваний" }
        return out
    }
}
