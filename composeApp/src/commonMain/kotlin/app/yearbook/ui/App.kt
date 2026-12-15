package app.yearbook.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import app.yearbook.ui.screens.MediaScreen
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuite
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldLayout
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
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
    /** Только телефон: музыка, аниме и манга одной вкладкой, чтобы нижняя панель не переполнялась. */
    MEDIA("Медиа", AppIcons.Media),
    MUSIC("Музыка", AppIcons.Music),
    ANIME("Аниме", AppIcons.Anime),
    MANGA("Манга", AppIcons.Manga),
    MOVIES("Кино", AppIcons.Movies),
    GACHA("Крутки", AppIcons.Gacha),
    HABITS("Привычки", AppIcons.Habits),
    WRAPPED("Итоги", AppIcons.Wrapped),
    FRIENDS("Друзья", AppIcons.Friends),
    PROFILE("Профиль", AppIcons.Profile),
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

/** Действия верхней строки, доступные с любого экрана (на телефоне нет места в нижней панели). */
class AppActions(val openProfile: (() -> Unit)?, val nick: String?, val isDark: Boolean, val toggleTheme: () -> Unit, val openSearch: () -> Unit = {})

val LocalAppActions = staticCompositionLocalOf<AppActions?> { null }

@Composable
fun YearbookApp(vm: AppViewModel) {
    val mode by vm.themeMode.collectAsState()
    val palette by vm.palette.collectAsState()
    YearbookTheme(mode, palette, dynamic = vm.platform::dynamicColors) {
        val bg = MaterialTheme.colorScheme.background
        val fg = MaterialTheme.colorScheme.onBackground
        androidx.compose.runtime.LaunchedEffect(bg, fg) {
            vm.platform.onThemeColors(bg.toArgb(), fg.toArgb(), bg.luminance() < 0.5f)
        }
        var destination by rememberSaveable { mutableStateOf(Destination.OVERVIEW) }
        androidx.compose.runtime.LaunchedEffect(destination) { app.yearbook.log.Log.d("ui") { "раздел: ${destination.name}" } }
        val width = currentWidthClass()
        // Телефон на боку широкий, но низкий: в рейку помещаются только пять телефонных пунктов.
        val lowHeight = !vm.platform.isDesktop &&
            !currentWindowAdaptiveInfo().windowSizeClass.isHeightAtLeastBreakpoint(WindowSizeClass.HEIGHT_DP_MEDIUM_LOWER_BOUND)
        val compact = width == WidthClass.COMPACT || lowHeight
        // Телефон — нижняя панель; планшет и обычное окно — рейка; широкое окно — постоянное меню.
        val layout = when (width) {
            WidthClass.COMPACT -> NavigationSuiteType.NavigationBar
            WidthClass.MEDIUM, WidthClass.EXPANDED -> NavigationSuiteType.NavigationRail
            WidthClass.LARGE -> NavigationSuiteType.NavigationDrawer
        }
        // Что в меню и в каком порядке, решает пользователь (Layout.kt). На телефоне — пять пунктов внизу, остальное из профиля.
        val sections by vm.sections.collectAsState()
        val phone by vm.phoneBar.collectAsState()
        val nick by vm.nick.collectAsState()
        val visible = remember(sections) { sections.filter { it.visible }.map { it.value }.toSet() }
        val items = if (compact) Sections.phoneBar(phone, visible) else listOf(Destination.OVERVIEW) + sections.filter { it.visible }.map { it.value }
        val current = Sections.resolve(destination, compact, visible)
        val selected = if (current !in items && current in Sections.media) Destination.MEDIA else current
        val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        // Период показанных данных (не выбранный: расчёт нового занимает время) — по нему графики проигрывают появление.
        val shownPeriod by remember { vm.dashboard.map { it?.choice }.distinctUntilChanged() }.collectAsState(null)
        val actions = AppActions(
            openProfile = { vm.nav.clear(); destination = Destination.PROFILE }.takeIf { compact },
            nick = nick,
            isDark = dark,
            toggleTheme = { vm.toggleDark(dark) },
            openSearch = { vm.nav.open(Entity.Search()) },
        )
        // Телефон: «Назад» с любой вкладки ведёт на «Обзор», а уже оттуда — из приложения. Страницы внутри вкладок
        // объявляют свои обработчики позже, поэтому срабатывают раньше этого.
        androidx.navigationevent.compose.NavigationBackHandler(
            state = androidx.navigationevent.compose.rememberNavigationEventState(androidx.navigationevent.NavigationEventInfo.None),
            isBackEnabled = compact && current != Destination.OVERVIEW,
            onBackCompleted = { destination = Destination.OVERVIEW },
        )
        val open: (Destination) -> Unit = { destination = it; vm.nav.clear() }
        Surface(color = MaterialTheme.colorScheme.background) {
        NavigationSuiteScaffoldLayout(
            layoutType = layout,
            navigationSuite = {
                if (compact) NavigationSuite(layoutType = layout) {
                    items.forEach { d ->
                        item(
                            selected = d == selected,
                            onClick = { open(d) },
                            icon = { Icon(d.icon, contentDescription = d.title) },
                            label = { Text(d.title, maxLines = 1, softWrap = false) },
                        )
                    }
                } else {
                    val data by vm.dataVersion.collectAsState()
                    SideMenu(layout == NavigationSuiteType.NavigationDrawer, items, current, nick, remember(data) { vm.lastSyncAgo() }, open)
                }
            },
        ) {
            // Edge-to-edge на Android: контент не должен заходить под статус-бар и вырез камеры.
            Surface(
                color = MaterialTheme.colorScheme.background,
                modifier = Modifier
                    // Отступ под панель навигации уже учла она сама: иначе снизу (или слева) он сложился бы дважды.
                    .consumeWindowInsets(WindowInsets.safeDrawing.only(if (layout == NavigationSuiteType.NavigationBar) WindowInsetsSides.Bottom else WindowInsetsSides.Start))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
            ) {
                // На сверхшироком экране содержимое центрируется: формы узкие, статистика шире.
                val maxWidth = when (current) {
                    Destination.SETTINGS, Destination.PROFILE -> 860.dp
                    Destination.HABITS, Destination.GAMES -> 1500.dp
                    else -> 1400.dp
                }
                CompositionLocalProvider(LocalAppActions provides actions, app.yearbook.ui.charts.LocalRevealKey provides shownPeriod) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.widthIn(max = maxWidth).fillMaxSize()) {
                            if (!app.yearbook.ui.screens.EntityHost(vm, width)) when (current) {
                                Destination.OVERVIEW -> OverviewScreen(vm, width, onOpenSettings = { destination = Destination.SETTINGS })
                                Destination.GAMES -> GamesScreen(vm)
                                Destination.MEDIA -> MediaScreen(vm, width)
                                Destination.MUSIC -> MusicScreen(vm, width)
                                Destination.ANIME -> AnimeScreen(vm, width)
                                Destination.MANGA -> MangaScreen(vm, width)
                                Destination.MOVIES -> app.yearbook.ui.screens.MoviesScreen(vm, width)
                                Destination.GACHA -> app.yearbook.ui.screens.GachaScreen(vm, width)
                                Destination.HABITS -> HabitsScreen(vm)
                                Destination.WRAPPED -> WrappedScreen(vm, width)
                                Destination.FRIENDS -> app.yearbook.ui.screens.FriendsScreen(vm, width)
                                Destination.PROFILE -> app.yearbook.ui.screens.ProfileScreen(vm, compact, onOpen = open)
                                Destination.SETTINGS -> SettingsScreen(vm, onBack = { destination = Destination.OVERVIEW }.takeIf { compact })
                            }
                        }
                        androidx.compose.foundation.layout.Column(
                            Modifier.align(Alignment.BottomEnd).padding(16.dp), horizontalAlignment = Alignment.End,
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        ) {
                            app.yearbook.ui.screens.AuthProblemBanner(vm, onOpenSettings = { vm.nav.clear(); destination = Destination.SETTINGS })
                            app.yearbook.ui.screens.UpdateBanner(vm)
                            app.yearbook.ui.screens.NewAppsBanner(vm, Modifier)
                            // В окне ПК сообщения показывает Main.kt: там они лежат поверх своей рамки.
                            if (!vm.platform.isDesktop) {
                                val toast by vm.toast.collectAsState()
                                androidx.compose.runtime.LaunchedEffect(toast) {
                                    if (toast?.endsWith("…") == false) { kotlinx.coroutines.delay(6_000); vm.toast.value = null }
                                }
                                toast?.let { StatusMessage(it) }
                            }
                        }
                    }
                }
            }
        }
        }
    }
}

/** Значки верхней строки: поиск, тема и (на телефоне) профиль — из него открываются настройки и все разделы. */
@Composable
fun TopActions(showProfile: Boolean = true) {
    val a = LocalAppActions.current ?: return
    IconButton(onClick = a.openSearch) { Icon(AppIcons.Search, "Поиск по всему") }
    IconButton(onClick = a.toggleTheme) {
        Icon(if (a.isDark) AppIcons.ThemeLight else AppIcons.ThemeDark, if (a.isDark) "Светлая тема" else "Тёмная тема")
    }
    if (showProfile) a.openProfile?.let { IconButton(onClick = it) { Avatar(a.nick, 28) } }
}

/** Сообщение о результате действия: успех — спокойным цветом с ✓, ошибка — красным. */
@Composable
fun StatusMessage(text: String?, modifier: Modifier = Modifier) {
    if (text.isNullOrBlank()) return
    val pending = text == "…"
    val error = !pending && (text.startsWith("Ошибка") || text.contains("недоступно") || text.contains("Ошибка:"))
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (error) colors.errorContainer else if (pending) colors.surfaceContainerHigh else colors.primaryContainer,
        contentColor = if (error) colors.onErrorContainer else if (pending) colors.onSurfaceVariant else colors.onPrimaryContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            (if (pending) "Подождите…" else if (error) "⚠ " else "✓ ") + if (pending) "" else text,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

/**
 * Переключатель периода: год/месяц и стрелки. Общий для всех аналитических экранов.
 * На телефоне — две строки (период + значки, затем стрелки и режим), чтобы ничего не сжималось.
 */
@Composable
fun PeriodBar(vm: AppViewModel, modifier: Modifier = Modifier, extra: @Composable () -> Unit = {}) {
    val choice by vm.period.collectAsState()
    val dataStart by vm.dataStart.collectAsState()
    val canPrev = remember(choice, dataStart) { vm.isAvailable(choice.previous()) }
    val canNext = remember(choice, dataStart) { vm.isAvailable(choice.next()) }
    val compact = LocalAppActions.current?.openProfile != null
    val prev = @Composable {
        IconButton(enabled = canPrev, onClick = { vm.setPeriod(choice.previous()) }) { if (canPrev) Icon(AppIcons.Back, "Предыдущий период") }
    }
    val next = @Composable {
        IconButton(enabled = canNext, onClick = { vm.setPeriod(choice.next()) }) { if (canNext) Icon(AppIcons.Next, "Следующий период") }
    }
    val modes = @Composable {
        FilterChip(selected = choice is PeriodChoice.Year, onClick = vm::yearMode, label = { Text("Год") })
        Spacer(Modifier.width(6.dp))
        FilterChip(selected = choice is PeriodChoice.Month, onClick = vm::monthMode, label = { Text("Месяц") })
    }
    if (compact) {
        Column(modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(choice.label(), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
                TopActions()
            }
            Row(verticalAlignment = Alignment.CenterVertically) { prev(); modes(); next(); Spacer(Modifier.weight(1f)); extra() }
        }
    } else BoxWithConstraints(modifier.fillMaxWidth()) {
        val label = @Composable { m: Modifier ->
            Text(choice.label(), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = m)
        }
        if (maxWidth < 460.dp) {
            Column(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) { prev(); label(Modifier.weight(1f)); next(); TopActions() }
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) { modes(); Spacer(Modifier.weight(1f)); extra() }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            prev()
            label(Modifier.weight(1f))
            modes()
            next()
            extra()
            TopActions()
        }
    }
}

@Composable
fun SectionCard(title: String, modifier: Modifier = Modifier.fillMaxWidth(), content: @Composable ColumnScope.() -> Unit) {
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
