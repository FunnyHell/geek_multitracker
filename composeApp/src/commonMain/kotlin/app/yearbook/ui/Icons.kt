package app.yearbook.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Собственный минимальный набор контурных иконок 24×24: без зависимости от material-icons
 * (артефакт для Compose Multiplatform больше не развивается, а полный набор раздувает бинарь).
 */
object AppIcons {
    private fun icon(name: String, block: PathBuilder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).path(
            stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round, pathBuilder = block,
        ).build()

    /** Двое: голова и плечи впереди, второй силуэт сзади. */
    val Friends = icon("friends") {
        moveTo(9f, 11f); arcTo(3.5f, 3.5f, 0f, true, true, 9f, 4f); arcTo(3.5f, 3.5f, 0f, true, true, 9f, 11f)
        moveTo(2.5f, 20f); curveTo(2.5f, 16f, 5.5f, 14f, 9f, 14f); curveTo(12.5f, 14f, 15.5f, 16f, 15.5f, 20f)
        moveTo(15f, 4.3f); arcTo(3.3f, 3.3f, 0f, false, true, 15f, 10.7f)
        moveTo(17.5f, 14.3f); curveTo(19.8f, 15f, 21.5f, 16.8f, 21.5f, 20f)
    }
    /** Один человек: голова и плечи. */
    val Profile = icon("profile") {
        moveTo(12f, 12f); arcTo(4f, 4f, 0f, true, true, 12f, 4f); arcTo(4f, 4f, 0f, true, true, 12f, 12f)
        moveTo(4f, 21f); curveTo(4f, 17f, 7.5f, 15f, 12f, 15f); curveTo(16.5f, 15f, 20f, 17f, 20f, 21f)
    }
    val Up = icon("up") { moveTo(5f, 15f); lineTo(12f, 8f); lineTo(19f, 15f) }
    val Down = icon("down") { moveTo(5f, 9f); lineTo(12f, 16f); lineTo(19f, 9f) }
    /** Карандаш. */
    val Edit = icon("edit") {
        moveTo(4f, 20f); lineTo(5f, 15.5f); lineTo(16f, 4.5f); lineTo(19.5f, 8f); lineTo(8.5f, 19f); close(); moveTo(13.5f, 7f); lineTo(17f, 10.5f)
    }
    val Grid = icon("grid") {
        moveTo(4f, 4f); lineTo(10f, 4f); lineTo(10f, 10f); lineTo(4f, 10f); close(); moveTo(14f, 4f); lineTo(20f, 4f); lineTo(20f, 10f); lineTo(14f, 10f); close()
        moveTo(4f, 14f); lineTo(10f, 14f); lineTo(10f, 20f); lineTo(4f, 20f); close(); moveTo(14f, 14f); lineTo(20f, 14f); lineTo(20f, 20f); lineTo(14f, 20f); close()
    }
    val Rows = icon("rows") { moveTo(4f, 6f); lineTo(20f, 6f); moveTo(4f, 12f); lineTo(20f, 12f); moveTo(4f, 18f); lineTo(20f, 18f) }
    val Overview = icon("overview") {
        moveTo(4f, 20f); lineTo(4f, 12f); moveTo(10f, 20f); lineTo(10f, 6f); moveTo(16f, 20f); lineTo(16f, 10f)
        moveTo(21f, 20f); lineTo(21f, 4f); moveTo(2f, 21f); lineTo(22f, 21f)
    }
    val Games = icon("games") {
        moveTo(7f, 7f); lineTo(17f, 7f); curveTo(20f, 7f, 22f, 10f, 22f, 13f); curveTo(22f, 17f, 19f, 18f, 17f, 16f)
        lineTo(15f, 14f); lineTo(9f, 14f); lineTo(7f, 16f); curveTo(5f, 18f, 2f, 17f, 2f, 13f); curveTo(2f, 10f, 4f, 7f, 7f, 7f); close()
        moveTo(7f, 9.5f); lineTo(7f, 12.5f); moveTo(5.5f, 11f); lineTo(8.5f, 11f); moveTo(16f, 10f); lineTo(16f, 10.1f); moveTo(18f, 12f); lineTo(18f, 12.1f)
    }
    val Music = icon("music") {
        moveTo(9f, 18f); lineTo(9f, 5f); lineTo(20f, 3f); lineTo(20f, 16f)
        moveTo(9f, 18f); arcTo(3f, 3f, 0f, true, true, 3f, 18f); arcTo(3f, 3f, 0f, true, true, 9f, 18f)
        moveTo(20f, 16f); arcTo(3f, 3f, 0f, true, true, 14f, 16f); arcTo(3f, 3f, 0f, true, true, 20f, 16f)
    }
    val Gacha = icon("gacha") {
        moveTo(12f, 3f); lineTo(14.6f, 8.6f); lineTo(20.5f, 9.3f); lineTo(16.1f, 13.4f); lineTo(17.3f, 19.3f)
        lineTo(12f, 16.3f); lineTo(6.7f, 19.3f); lineTo(7.9f, 13.4f); lineTo(3.5f, 9.3f); lineTo(9.4f, 8.6f); close()
    }
    val Movies = icon("movies") {
        moveTo(4f, 5f); lineTo(20f, 5f); lineTo(20f, 19f); lineTo(4f, 19f); close()
        moveTo(8f, 5f); lineTo(8f, 19f); moveTo(16f, 5f); lineTo(16f, 19f)
        moveTo(4f, 9.5f); lineTo(8f, 9.5f); moveTo(4f, 14.5f); lineTo(8f, 14.5f)
        moveTo(16f, 9.5f); lineTo(20f, 9.5f); moveTo(16f, 14.5f); lineTo(20f, 14.5f)
    }
    val Anime = icon("anime") {
        moveTo(3f, 6f); lineTo(21f, 6f); lineTo(21f, 18f); lineTo(3f, 18f); close()
        moveTo(8f, 21f); lineTo(16f, 21f); moveTo(10f, 9.5f); lineTo(15f, 12f); lineTo(10f, 14.5f); close()
    }
    /** Раскрытая книга. */
    val Manga = icon("manga") {
        moveTo(12f, 6f); lineTo(12f, 20f)
        moveTo(12f, 6f); curveTo(10f, 4.5f, 6f, 4f, 3f, 5f); lineTo(3f, 19f); curveTo(6f, 18f, 10f, 18.5f, 12f, 20f)
        moveTo(12f, 6f); curveTo(14f, 4.5f, 18f, 4f, 21f, 5f); lineTo(21f, 19f); curveTo(18f, 18f, 14f, 18.5f, 12f, 20f)
    }
    val Habits = icon("habits") {
        moveTo(12f, 3f); arcTo(9f, 9f, 0f, true, true, 11.99f, 3f); moveTo(8f, 12f); lineTo(11f, 15f); lineTo(16.5f, 9f)
    }
    val Wrapped = icon("wrapped") {
        moveTo(12f, 2f); lineTo(14.2f, 9.2f); lineTo(21.5f, 9.6f); lineTo(15.8f, 14.2f); lineTo(17.8f, 21.4f)
        lineTo(12f, 17.2f); lineTo(6.2f, 21.4f); lineTo(8.2f, 14.2f); lineTo(2.5f, 9.6f); lineTo(9.8f, 9.2f); close()
    }
    /** Шестерёнка: 8 зубцов вокруг кольца. */
    val Settings = icon("settings") {
        val teeth = 8
        for (i in 0 until teeth * 4) {
            val a = (i / (teeth * 4f)) * 2f * PI.toFloat() - PI.toFloat() / (teeth * 2)
            val r = if ((i / 2) % 2 == 0) 10.2f else 7.6f
            val x = 12f + r * cos(a); val y = 12f + r * sin(a)
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
        moveTo(15f, 12f); arcTo(3f, 3f, 0f, true, true, 9f, 12f); arcTo(3f, 3f, 0f, true, true, 15f, 12f)
    }
    /** Солнце — переключатель светлой/тёмной темы. */
    val ThemeLight = icon("theme-light") {
        moveTo(16f, 12f); arcTo(4f, 4f, 0f, true, true, 8f, 12f); arcTo(4f, 4f, 0f, true, true, 16f, 12f)
        moveTo(12f, 2f); lineTo(12f, 4f); moveTo(12f, 20f); lineTo(12f, 22f); moveTo(2f, 12f); lineTo(4f, 12f); moveTo(20f, 12f); lineTo(22f, 12f)
        moveTo(4.9f, 4.9f); lineTo(6.3f, 6.3f); moveTo(17.7f, 17.7f); lineTo(19.1f, 19.1f); moveTo(4.9f, 19.1f); lineTo(6.3f, 17.7f); moveTo(17.7f, 6.3f); lineTo(19.1f, 4.9f)
    }
    /** Луна. */
    val ThemeDark = icon("theme-dark") {
        moveTo(20f, 14.5f); arcTo(8.5f, 8.5f, 0f, true, true, 9.5f, 4f); arcTo(7f, 7f, 0f, false, false, 20f, 14.5f); close()
    }
    /** Медиа: экран с нотой. */
    val Media = icon("media") {
        moveTo(3f, 5f); lineTo(21f, 5f); lineTo(21f, 17f); lineTo(3f, 17f); close(); moveTo(8f, 21f); lineTo(16f, 21f)
        moveTo(10f, 8.5f); lineTo(15f, 11f); lineTo(10f, 13.5f); close()
    }
    val Search = icon("search") {
        moveTo(17f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 4f, 10.5f); arcTo(6.5f, 6.5f, 0f, true, true, 17f, 10.5f)
        moveTo(15.5f, 15.5f); lineTo(21f, 21f)
    }
    val Close = icon("close") { moveTo(6f, 6f); lineTo(18f, 18f); moveTo(18f, 6f); lineTo(6f, 18f) }
    val Play = icon("play") { moveTo(7f, 4f); lineTo(19f, 12f); lineTo(7f, 20f); close() }
    val Stop = icon("stop") { moveTo(6f, 6f); lineTo(18f, 6f); lineTo(18f, 18f); lineTo(6f, 18f); close() }
    val Add = icon("add") { moveTo(12f, 5f); lineTo(12f, 19f); moveTo(5f, 12f); lineTo(19f, 12f) }
    val Sync = icon("sync") {
        moveTo(20f, 8f); arcTo(8.5f, 8.5f, 0f, false, false, 4.5f, 9f); moveTo(4f, 16f); arcTo(8.5f, 8.5f, 0f, false, false, 19.5f, 15f)
        moveTo(20f, 3f); lineTo(20f, 8f); lineTo(15f, 8f); moveTo(4f, 21f); lineTo(4f, 16f); lineTo(9f, 16f)
    }
    val Back = icon("back") { moveTo(15f, 5f); lineTo(8f, 12f); lineTo(15f, 19f) }
    val Next = icon("next") { moveTo(9f, 5f); lineTo(16f, 12f); lineTo(9f, 19f) }
}
