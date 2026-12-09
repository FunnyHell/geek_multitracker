package app.yearbook.daemon

/**
 * Значок Yearbook для трея: те же столбики, что в tools/make_icons.py и ic_launcher_foreground.xml.
 * Рисуется в памяти под нужный размер (16–32 px в зависимости от масштаба экрана), без файлов-ресурсов.
 */
object AppIcon {
    private const val BG = 0xFF1B1E2A.toInt()
    private val bars = listOf(
        Triple(0.18, 0.27, 0xFF6C8EF5.toInt()),
        Triple(0.353, 0.43, 0xFF3DDC97.toInt()),
        Triple(0.527, 0.33, 0xFFFF7AA8.toInt()),
        Triple(0.70, 0.53, 0xFFFFC857.toInt()),
    )
    private const val W = 0.12
    private const val BASE = 0.765
    private const val RADIUS = 0.22

    private fun inRoundRect(x: Double, y: Double, x0: Double, y0: Double, x1: Double, y1: Double, r: Double): Boolean {
        if (x < x0 || x > x1 || y < y0 || y > y1) return false
        val cx = x.coerceIn(x0 + r, x1 - r)
        val cy = y.coerceIn(y0 + r, y1 - r)
        val dx = x - cx; val dy = y - cy
        return dx * dx + dy * dy <= r * r
    }

    private fun colorAt(x: Double, y: Double): Int? {
        for ((x0, h, c) in bars) if (inRoundRect(x, y, x0, BASE - h, x0 + W, BASE, 0.025)) return c
        return if (inRoundRect(x, y, 0.0, 0.0, 1.0, 1.0, RADIUS)) BG else null
    }

    /** Пиксели ARGB (прозрачность не премультиплицирована), строки сверху вниз. */
    fun pixels(n: Int): IntArray {
        val ss = 4
        return IntArray(n * n) { i ->
            val px = i % n; val py = i / n
            var a = 0; var r = 0; var g = 0; var b = 0
            for (sy in 0 until ss) for (sx in 0 until ss) {
                val c = colorAt((px + (sx + 0.5) / ss) / n, (py + (sy + 0.5) / ss) / n) ?: continue
                a++; r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF
            }
            if (a == 0) 0 else ((a * 255 / (ss * ss)) shl 24) or ((r / a) shl 16) or ((g / a) shl 8) or (b / a)
        }
    }
}
