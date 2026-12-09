package app.yearbook.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import app.yearbook.ui.screens.AnimeMangaScreen
import app.yearbook.ui.screens.AnimeScreen
import app.yearbook.ui.screens.MangaScreen
import app.yearbook.ui.screens.GamesScreen
import app.yearbook.ui.screens.HabitsScreen
import app.yearbook.ui.screens.MusicScreen
import app.yearbook.ui.screens.OverviewScreen
import app.yearbook.ui.screens.SettingsScreen
import app.yearbook.ui.screens.WrappedScreen
import app.yearbook.ui.theme.YearbookTheme

enum class Destination(val title: String, val icon: ImageVector) {
    OVERVIEW("Обзор", AppIcons.Overview),
    GAMES("Игры", AppIcons.Games),
    MUSIC("Музыка", AppIcons.Music),
    ANIME("Аниме", AppIcons.Anime),
    MANGA("Манга", AppIcons.Manga),
    HABITS("Привычки", AppIcons.Habits),
    WRAPPED("Итоги", AppIcons.Wrapped),
    SETTINGS("Настройки", AppIcons.Settings),
}

/** Класс ширины окна — основа адаптации: телефон (Compact), планшет (Medium), широкий экран (Expanded/Large). */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED, LARGE }

@Composable
fun currentWidthClass(): WidthClass {
    // Классы Large/XLarge (≥1200 dp) нужно включить явно, иначе широкое окно десктопа будет просто Expanded.
    val wsc = currentWindowAdaptiveInfo(supportLargeAndXLargeWidth = true).windowSizeClass
    return when {
        wsc.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_LARGE_LOWER_BOUND) -> WidthClass.LARGE
        wsc.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND) -> WidthClass.EXPANDED
        wsc.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND) -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }
}

@Composable
fun YearbookApp(vm: AppViewModel) {
    YearbookTheme {
        var destination by rememberSaveable { mutableStateOf(Destination.OVERVIEW) }
        val width = currentWidthClass()
        // Телефон — нижняя панель; планшет и обычное окно — рейка; широкое окно — постоянное меню.
        val layout = when (width) {
            WidthClass.COMPACT -> NavigationSuiteType.NavigationBar
            WidthClass.MEDIUM, WidthClass.EXPANDED -> NavigationSuiteType.NavigationRail
            WidthClass.LARGE -> NavigationSuiteType.NavigationDrawer
        }
        val items = if (width == WidthClass.COMPACT) Destination.entries.filter { it != Destination.SETTINGS && it != Destination.MANGA } else Destination.entries
        NavigationSuiteScaffold(
            layoutType = layout,
            navigationSuiteItems = {
                items.forEach { d ->
                    item(
                        selected = d == destination,
                        onClick = { destination = d },
                        icon = { Icon(d.icon, contentDescription = d.title) },
                        label = { Text(d.title) },
                    )
                }
            },
        ) {
            // Edge-to-edge на Android: контент не должен заходить под статус-бар и вырез камеры.
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                when (destination) {
                    Destination.OVERVIEW -> OverviewScreen(vm, width, onOpenSettings = { destination = Destination.SETTINGS })
                    Destination.GAMES -> GamesScreen(vm)
                    Destination.MUSIC -> MusicScreen(vm, width)
                    Destination.ANIME -> if (width == WidthClass.COMPACT) AnimeMangaScreen(vm, width) else AnimeScreen(vm, width)
                    Destination.MANGA -> MangaScreen(vm, width)
                    Destination.HABITS -> HabitsScreen(vm)
                    Destination.WRAPPED -> WrappedScreen(vm, width)
                    Destination.SETTINGS -> SettingsScreen(vm)
                }
            }
        }
    }
}

/** Переключатель периода: год/месяц и стрелки. Общий для всех аналитических экранов. */
@Composable
fun PeriodBar(vm: AppViewModel, modifier: Modifier = Modifier, onOpenSettings: (() -> Unit)? = null) {
    val choice by vm.period.collectAsState()
    val dataStart by vm.dataStart.collectAsState()
    val canPrev = remember(choice, dataStart) { vm.isAvailable(choice.previous()) }
    val canNext = remember(choice, dataStart) { vm.isAvailable(choice.next()) }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = canPrev, onClick = { vm.setPeriod(choice.previous()) }) {
            if (canPrev) Icon(AppIcons.Back, "Предыдущий период")
        }
        Text(choice.label(), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        FilterChip(selected = choice is PeriodChoice.Year, onClick = vm::yearMode, label = { Text("Год") })
        Spacer(Modifier.width(6.dp))
        FilterChip(selected = choice is PeriodChoice.Month, onClick = vm::monthMode, label = { Text("Месяц") })
        IconButton(enabled = canNext, onClick = { vm.setPeriod(choice.next()) }) {
            if (canNext) Icon(AppIcons.Next, "Следующий период")
        }
        // На телефоне «Настройки» не помещаются в нижнюю панель — вход с экрана «Обзор».
        if (onOpenSettings != null) IconButton(onClick = onOpenSettings) { Icon(AppIcons.Settings, "Настройки") }
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
fun EmptyHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
