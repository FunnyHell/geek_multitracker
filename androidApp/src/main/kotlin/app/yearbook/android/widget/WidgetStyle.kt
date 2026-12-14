package app.yearbook.android.widget

import android.content.Context
import android.os.Build
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.glance.color.ColorProvider
import androidx.glance.unit.ColorProvider
import app.yearbook.ui.theme.Palette
import app.yearbook.ui.theme.ThemeMode
import app.yearbook.ui.theme.paletteScheme

/**
 * Внешний вид одного виджета: у каждого свой, хранится в его состоянии Glance и удаляется вместе с ним.
 * Значения по умолчанию — вид, который был до появления настроек.
 */
data class WidgetStyle(
    val palette: Palette = Palette.DYNAMIC,
    val mode: ThemeMode = ThemeMode.SYSTEM,
    /** Непрозрачность фона, %. */
    val opacity: Int = 100,
    /** Скругление углов, dp. Раньше Android 12 система его не умеет. */
    val radius: Int = 20,
    /** Размер текста, %. */
    val text: Int = 100,
    /** Сколько строк показывать, не больше. */
    val rows: Int = 4,
    val title: Boolean = true,
    /** Строка «За 7 дней» в сводке. */
    val week: Boolean = true,
) {
    fun save(p: MutablePreferences) {
        p[PALETTE] = palette.name; p[MODE] = mode.name; p[OPACITY] = opacity; p[RADIUS] = radius
        p[TEXT] = text; p[ROWS] = rows; p[TITLE] = title; p[WEEK] = week
    }

    companion object {
        const val MAX_ROWS = 8
        private val PALETTE = stringPreferencesKey("style.palette")
        private val MODE = stringPreferencesKey("style.mode")
        private val OPACITY = intPreferencesKey("style.opacity")
        private val RADIUS = intPreferencesKey("style.radius")
        private val TEXT = intPreferencesKey("style.text")
        private val ROWS = intPreferencesKey("style.rows")
        private val TITLE = booleanPreferencesKey("style.title")
        private val WEEK = booleanPreferencesKey("style.week")

        fun of(p: Preferences): WidgetStyle {
            val d = WidgetStyle()
            return WidgetStyle(
                Palette.entries.firstOrNull { it.name == p[PALETTE] } ?: d.palette,
                ThemeMode.entries.firstOrNull { it.name == p[MODE] } ?: d.mode,
                (p[OPACITY] ?: d.opacity).coerceIn(0, 100), (p[RADIUS] ?: d.radius).coerceIn(0, 40),
                (p[TEXT] ?: d.text).coerceIn(50, 200), (p[ROWS] ?: d.rows).coerceIn(1, MAX_ROWS), p[TITLE] ?: d.title, p[WEEK] ?: d.week,
            )
        }
    }
}

/** Цвета виджета: палитры те же, что в приложении. */
class WidgetColors(context: Context, private val style: WidgetStyle) {
    private val light = scheme(context, dark = false)
    private val dark = scheme(context, dark = true)

    private fun scheme(context: Context, dark: Boolean): ColorScheme =
        (if (style.palette == Palette.DYNAMIC) systemScheme(context, dark) else null)
            ?: paletteScheme(if (style.palette == Palette.DYNAMIC) Palette.OCEAN else style.palette, dark)

    /** «Как в системе» — пара цветов: светлая и тёмная тема переключатся без обновления виджета. */
    private fun pick(color: (ColorScheme) -> Color): ColorProvider = when (style.mode) {
        ThemeMode.SYSTEM -> ColorProvider(day = color(light), night = color(dark))
        ThemeMode.LIGHT -> ColorProvider(color(light))
        ThemeMode.DARK -> ColorProvider(color(dark))
    }

    val background = pick { it.surfaceContainer.copy(alpha = style.opacity / 100f) }
    val text = pick { it.onSurface }
    val dim = pick { it.onSurfaceVariant }
    val accent = pick { it.primary }
    val onAccent = pick { it.onPrimary }

    companion object {
        /** Цвета обоев (Material You); раньше Android 12 их нет. */
        fun systemScheme(context: Context, dark: Boolean): ColorScheme? = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> null
            dark -> dynamicDarkColorScheme(context)
            else -> dynamicLightColorScheme(context)
        }
    }
}
