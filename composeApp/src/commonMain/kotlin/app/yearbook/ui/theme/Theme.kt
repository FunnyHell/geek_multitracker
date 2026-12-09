package app.yearbook.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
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

private val Dark = darkColorScheme(
    primary = Color(0xFF9CC2FF),
    onPrimary = Color(0xFF0B2A55),
    primaryContainer = Color(0xFF1C3D6E),
    secondary = Color(0xFFFFB68A),
    tertiary = Color(0xFF7FD8BE),
    background = Color(0xFF0F1115),
    surface = Color(0xFF14171C),
    surfaceContainer = Color(0xFF1A1E24),
    surfaceContainerHigh = Color(0xFF20252C),
    onSurface = Color(0xFFE3E6EB),
    onSurfaceVariant = Color(0xFFA9B0BA),
)

private val Light = lightColorScheme(
    primary = Color(0xFF2A5CAA),
    secondary = Color(0xFFB8551F),
    tertiary = Color(0xFF1E7A62),
    background = Color(0xFFF7F8FA),
    surface = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF0F2F5),
)

private val AppTypography = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
    )
}

@Composable
fun YearbookTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = AppTypography, content = content)
}

/** Цвета категорий фиксированы: одна и та же категория одинакова на всех графиках и в Итогах. */
object CategoryColors {
    fun of(c: ActivityCategory): Color = when (c) {
        ActivityCategory.GAMES -> Color(0xFF6C8EF5)
        ActivityCategory.MUSIC -> Color(0xFF3DDC97)
        ActivityCategory.ANIME -> Color(0xFFFF7AA8)
        ActivityCategory.MANGA -> Color(0xFFC79BFF)
        ActivityCategory.BOOKS -> Color(0xFFFFC857)
        ActivityCategory.STUDY -> Color(0xFF4CC9F0)
        ActivityCategory.WORKOUT -> Color(0xFFFF8C42)
        ActivityCategory.PROJECTS -> Color(0xFF9EE493)
        ActivityCategory.APPS -> Color(0xFF8D99AE)
        ActivityCategory.OTHER -> Color(0xFFB0A8B9)
    }
}

val NumberStyle = TextStyle(fontWeight = FontWeight.Bold, fontSize = 40.sp, letterSpacing = (-1).sp)
