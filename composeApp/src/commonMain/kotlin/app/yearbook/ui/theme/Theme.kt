package app.yearbook.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.yearbook.domain.ActivityCategory

/** Светлая/тёмная: по системе или вручную. */
enum class ThemeMode(val title: String) { SYSTEM("Как в системе"), LIGHT("Светлая"), DARK("Тёмная") }

/** Палитры. DYNAMIC — цвета обоев/системы (Android 12+), на остальных платформах — как OCEAN. */
enum class Palette(val title: String, val seed: Color) {
    DYNAMIC("Цвета системы", Color(0xFF2A5CAA)),
    OCEAN("Океан", Color(0xFF2A5CAA)),
    FOREST("Лес", Color(0xFF2E7D4F)),
    SAKURA("Сакура", Color(0xFFC2185B)),
    AMBER("Янтарь", Color(0xFFB8641F)),
    LAVENDER("Лаванда", Color(0xFF6A4FB3)),
    MIDNIGHT("Полночь (AMOLED)", Color(0xFF5C7CFA)),
}

private fun Color.mix(other: Color, t: Float) = Color(
    red = red + (other.red - red) * t, green = green + (other.green - green) * t, blue = blue + (other.blue - blue) * t, alpha = 1f,
)

/** Схема из одного «семени»: оттенки акцента и слегка тонированные поверхности. */
fun paletteScheme(p: Palette, dark: Boolean): ColorScheme {
    val seed = p.seed
    return if (dark) {
        val black = p == Palette.MIDNIGHT
        val bg = if (black) Color.Black else Color(0xFF0F1115).mix(seed, 0.04f)
        darkColorScheme(
            primary = seed.mix(Color.White, 0.55f),
            onPrimary = seed.mix(Color.Black, 0.7f),
            primaryContainer = seed.mix(Color.Black, 0.45f),
            onPrimaryContainer = seed.mix(Color.White, 0.85f),
            secondary = Color(0xFFFFB68A),
            tertiary = Color(0xFF7FD8BE),
            secondaryContainer = seed.mix(Color.Black, 0.55f),
            onSecondaryContainer = seed.mix(Color.White, 0.85f),
            background = bg,
            surface = if (black) Color.Black else Color(0xFF14171C).mix(seed, 0.04f),
            surfaceContainer = if (black) Color(0xFF0E0F12) else Color(0xFF1A1E24).mix(seed, 0.05f),
            surfaceContainerHigh = if (black) Color(0xFF16181C) else Color(0xFF20252C).mix(seed, 0.06f),
            surfaceContainerHighest = if (black) Color(0xFF1E2126) else Color(0xFF282D35).mix(seed, 0.06f),
            onSurface = Color(0xFFE3E6EB),
            onSurfaceVariant = Color(0xFFA9B0BA),
            outline = Color(0xFF59606B),
            outlineVariant = Color(0xFF353B44),
        )
    } else {
        lightColorScheme(
            primary = seed,
            onPrimary = Color.White,
            primaryContainer = seed.mix(Color.White, 0.8f),
            onPrimaryContainer = seed.mix(Color.Black, 0.6f),
            secondary = Color(0xFFB8551F),
            tertiary = Color(0xFF1E7A62),
            secondaryContainer = seed.mix(Color.White, 0.82f),
            onSecondaryContainer = seed.mix(Color.Black, 0.6f),
            background = Color(0xFFF7F8FA).mix(seed, 0.03f),
            surface = Color.White,
            surfaceContainer = Color(0xFFF0F2F5).mix(seed, 0.04f),
            surfaceContainerHigh = Color(0xFFE8EBEF).mix(seed, 0.05f),
            surfaceContainerHighest = Color(0xFFE0E4E9).mix(seed, 0.05f),
        )
    }
}

private val AppTypography = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

/**
 * [dynamic] — системная схема (Android 12+ Material You) или null, если платформа её не даёт.
 */
@Composable
fun YearbookTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    palette: Palette = Palette.OCEAN,
    dynamic: ((Boolean) -> ColorScheme?)? = null,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = (if (palette == Palette.DYNAMIC) dynamic?.invoke(dark) else null)
        ?: paletteScheme(if (palette == Palette.DYNAMIC) Palette.OCEAN else palette, dark)
    MaterialTheme(colorScheme = scheme, typography = AppTypography, content = content)
}

/** Цвета категорий фиксированы: одна и та же категория одинакова на всех графиках и в Итогах. */
/** Фирменные цвета источников: Spotify — зелёный, YouTube / YouTube Music — красный. */
object SourceColors {
    val Spotify = androidx.compose.ui.graphics.Color(0xFF1DB954)
    val YouTube = androidx.compose.ui.graphics.Color(0xFFFF3B3B)
}

object CategoryColors {
    /** Занятие под музыку — цвет занятия, смешанный с цветом музыки: виден и раздел, и то, что время общее. */
    fun of(s: app.yearbook.analytics.TimeState): Color =
        if (s.withMusic) androidx.compose.ui.graphics.lerp(of(s.main), of(ActivityCategory.MUSIC), 0.5f) else of(s.main)

    fun of(c: ActivityCategory): Color = when (c) {
        ActivityCategory.GAMES -> Color(0xFF6C8EF5)
        ActivityCategory.MUSIC -> Color(0xFF3DDC97)
        ActivityCategory.ANIME -> Color(0xFFFF7AA8)
        ActivityCategory.MANGA -> Color(0xFFC79BFF)
        ActivityCategory.BOOKS -> Color(0xFFFFC857)
        ActivityCategory.STUDY -> Color(0xFF4CC9F0)
        ActivityCategory.WORKOUT -> Color(0xFFFF8C42)
        ActivityCategory.PROJECTS -> Color(0xFF9EE493)
        ActivityCategory.MOVIES -> Color(0xFFE5484D)
        ActivityCategory.VIDEO -> Color(0xFFF4A261)
        ActivityCategory.APPS -> Color(0xFF8D99AE)
        ActivityCategory.OTHER -> Color(0xFFB0A8B9)
    }
}

val NumberStyle = TextStyle(fontWeight = FontWeight.Bold, fontSize = 40.sp, letterSpacing = (-1).sp)
