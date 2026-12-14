package app.yearbook.ui.screens

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.Ranked
import app.yearbook.analytics.TimeSplit
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.GenreDomain
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Dashboard
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.Layout
import app.yearbook.ui.LayoutItem
import app.yearbook.ui.OverviewTile
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.PeriodChoice
import app.yearbook.ui.SectionCard
import app.yearbook.ui.TileSize
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.AreaChart
import app.yearbook.ui.charts.BarSegment
import app.yearbook.ui.charts.OccupationBars
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.charts.StackedBar
import app.yearbook.ui.charts.StackedBarChart
import app.yearbook.ui.charts.StateStrip
import app.yearbook.ui.charts.WeekHourHeatmap
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle

@Composable
fun OverviewScreen(vm: AppViewModel, width: WidthClass, onOpenSettings: () -> Unit) {
    val dashboard by vm.dashboard.collectAsState()
    val d = dashboard
    val compact = width == WidthClass.COMPACT
    val tiles by vm.tiles(compact).collectAsState()
    var editing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        PeriodBar(vm, extra = {
            if (editing) Button(onClick = { editing = false }) { Text("Готово") }
            else IconButton(onClick = { editing = true }) { Icon(AppIcons.Edit, "Настроить обзор") }
        })
        if (d == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (d.stats.totalTrackedMs == 0L && !editing) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Пока пусто", style = MaterialTheme.typography.headlineMedium)
                EmptyHint("Подключите Steam, Spotify или MyAnimeList в настройках, запустите таймер привычки — и здесь появится статистика.")
                Button(onClick = onOpenSettings) { Text("Открыть настройки") }
            }
            return@Column
        }
        val shown = tiles.filter { it.visible && (editing || hasData(it.value, d, vm)) }
        val change = { items: List<LayoutItem<OverviewTile>> -> vm.setTiles(compact, items) }
        val grid = rememberLazyGridState()
        val drag = rememberTileDrag(grid, tiles, change)
        // Колонки по ширине: 1 на телефоне, 2–3 на планшете, 3–4 на широком окне.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = if (compact) 280.dp else 340.dp),
            state = grid,
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                shown, key = { it.value.name },
                span = {
                    GridItemSpan(
                        when (TileSize.of(it.size)) {
                            TileSize.SMALL -> 1
                            TileSize.WIDE -> minOf(2, maxLineSpan)
                            TileSize.FULL -> maxLineSpan
                        },
                    )
                },
            ) { item ->
                val tile = item.value
                if (!editing) Tile(tile, vm, d)
                else EditableTile(
                    item, compact, drag,
                    modifier = if (drag.active == tile) Modifier.zIndex(1f).graphicsLayer { drag.shift(tile).let { translationX = it.x; translationY = it.y }; alpha = 0.92f }
                    else Modifier.animateItem(),
                    first = tile == shown.first().value, last = tile == shown.last().value,
                    onStep = { forward -> change(Layout.step(tiles, tile, forward)) },
                    onChange = { c -> change(Layout.update(tiles, tile, c)) },
                ) { if (hasData(tile, d, vm)) Tile(tile, vm, d) else SectionCard(tile.title) { EmptyHint("За этот период данных нет — вне правки плитка не показывается.") } }
            }
            if (editing) item(key = "add", span = { GridItemSpan(maxLineSpan) }) {
                AddTiles(tiles.filter { !it.visible }.map { it.value }, onAdd = { t ->
                    // Добавленная встаёт последней: там её видно сразу, а на место её переставят.
                    change(Layout.update(tiles, t) { it.copy(visible = true) }.let { l -> l.filter { it.value != t } + l.filter { it.value == t } })
                }, onReset = { change(OverviewTile.defaults) })
            }
        }
    }
}

@Composable
private fun AddTiles(hidden: List<OverviewTile>, onAdd: (OverviewTile) -> Unit, onReset: () -> Unit) {
    SectionCard("Добавить плитку") {
        if (hidden.isEmpty()) EmptyHint("Все плитки уже на экране.")
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            hidden.forEach { t -> AssistChip(onClick = { onAdd(t) }, label = { Text(t.title) }, leadingIcon = { Icon(AppIcons.Add, null) }) }
        }
        TextButton(onClick = onReset) { Text("Вернуть как было") }
    }
}

/** Плитка в режиме правки: сверху — перетаскивание, порядок, ширина и «скрыть». */
@Composable
private fun EditableTile(
    item: LayoutItem<OverviewTile>, compact: Boolean, drag: TileDrag, modifier: Modifier, first: Boolean, last: Boolean,
    onStep: (forward: Boolean) -> Unit, onChange: ((LayoutItem<OverviewTile>) -> LayoutItem<OverviewTile>) -> Unit,
    content: @Composable () -> Unit,
) {
    Card(modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).padding(vertical = 12.dp).pointerInput(item.value) {
                    detectDragGestures(onDragStart = { drag.start(item.value) }, onDragEnd = drag::stop, onDragCancel = drag::stop) { change, by ->
                        change.consume()
                        drag.moveBy(by)
                    }
                },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(AppIcons.Rows, "Перетащить")
                Text(item.value.title, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // На телефоне колонка одна — ширина ничего не меняет.
            if (!compact) TextButton(onClick = { onChange { it.copy(size = TileSize.of(it.size).next.code) } }) { Text(TileSize.of(item.size).title, maxLines = 1) }
            IconButton(enabled = !first, onClick = { onStep(false) }) { Icon(AppIcons.Back, "Раньше") }
            IconButton(enabled = !last, onClick = { onStep(true) }) { Icon(AppIcons.Next, "Позже") }
            IconButton(onClick = { onChange { it.copy(visible = false) } }) { Icon(AppIcons.Close, "Скрыть") }
        }
        content()
    }
}

/**
 * Перетаскивание плиток: следим за центром взятой плитки; оказался над другой — меняем порядок.
 * После перестановки та же плитка не меняется снова, пока центр её не покинет: у плиток разная высота,
 * и без этого две соседние скакали бы туда-обратно.
 */
@Stable
private class TileDrag(private val grid: LazyGridState, private val items: () -> List<LayoutItem<OverviewTile>>, private val onChange: (List<LayoutItem<OverviewTile>>) -> Unit) {
    var active by mutableStateOf<OverviewTile?>(null)
        private set
    private var center by mutableStateOf(Offset.Zero)
    private var passed: String? = null

    private fun centerOf(tile: OverviewTile): Offset? = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == tile.name }
        ?.let { Offset(it.offset.x + it.size.width / 2f, it.offset.y + it.size.height / 2f) }

    fun start(tile: OverviewTile) { center = centerOf(tile) ?: return; active = tile; passed = null }
    fun stop() { active = null }
    fun shift(tile: OverviewTile): Offset = centerOf(tile)?.let { center - it } ?: Offset.Zero

    fun moveBy(by: Offset) {
        val tile = active ?: return
        center += by
        val over = grid.layoutInfo.visibleItemsInfo.firstOrNull {
            center.x >= it.offset.x && center.x < it.offset.x + it.size.width && center.y >= it.offset.y && center.y < it.offset.y + it.size.height
        }?.key as? String
        if (over == passed) return
        passed = over
        val target = OverviewTile.entries.firstOrNull { it.name == over && it != tile } ?: return
        onChange(Layout.move(items(), tile, target))
    }
}

@Composable
private fun rememberTileDrag(grid: LazyGridState, items: List<LayoutItem<OverviewTile>>, onChange: (List<LayoutItem<OverviewTile>>) -> Unit): TileDrag {
    val latest by rememberUpdatedState(items)
    val change by rememberUpdatedState(onChange)
    return remember(grid) { TileDrag(grid, { latest }) { change(it) } }
}

private fun hasData(t: OverviewTile, d: Dashboard, vm: AppViewModel): Boolean {
    val s = d.stats
    return when (t) {
        OverviewTile.TIME, OverviewTile.CATEGORIES, OverviewTile.TIMELINE, OverviewTile.RHYTHM -> true
        OverviewTile.NOW -> vm.graph.social.available
        OverviewTile.STEAM -> s.unattributedSteamMs > 0
        OverviewTile.FACTS -> d.facts.isNotEmpty()
        else -> ranked(t, s).isNotEmpty()
    }
}

private fun ranked(t: OverviewTile, s: PeriodStats): List<Ranked> = when (t) {
    OverviewTile.GAMES -> s.topGames
    OverviewTile.GAME_GENRES -> s.gameGenres
    OverviewTile.ARTISTS -> s.topArtists
    OverviewTile.TRACKS -> s.topTracks
    OverviewTile.ALBUMS -> s.topAlbums
    OverviewTile.MUSIC_GENRES -> s.musicGenres
    OverviewTile.ANIME -> s.topAnime
    OverviewTile.MANGA -> s.topManga
    OverviewTile.MOVIES -> s.topWatched
    OverviewTile.HABITS -> s.habits
    else -> emptyList()
}

@Composable
private fun Tile(t: OverviewTile, vm: AppViewModel, d: Dashboard) {
    val s = d.stats
    when (t) {
        OverviewTile.TIME -> TimeTile(d)
        OverviewTile.CATEGORIES -> SectionCard("Занятия") {
            OccupationBars(s)
            EmptyHint("Полоса — доля реального времени. Бледная часть шла одновременно: музыка звучала во время другого занятия.")
        }
        OverviewTile.TIMELINE -> TimelineCard(d)
        OverviewTile.RHYTHM -> SectionCard("Ритм недели") {
            WeekHourHeatmap(s.heatmap, MaterialTheme.colorScheme.primary, breakdown = s.heatmapByCategory, weeks = weeksSpanned(s.byDay.keys))
        }
        OverviewTile.NOW -> FriendsNowCard(vm)
        OverviewTile.STEAM -> SectionCard("Steam вне трекера") {
            Text(Fmt.hours(s.unattributedSteamMs), style = MaterialTheme.typography.headlineMedium)
            EmptyHint("Рост playtime в Steam сверх найденных сессий — игра на устройствах без коллектора (например, Steam Deck).")
        }
        OverviewTile.FACTS -> FunFactCard(d.facts)
        else -> {
            val (category, open) = when (t) {
                OverviewTile.GAMES -> ActivityCategory.GAMES to { r: Ranked -> Entity.Game(r.id) }
                OverviewTile.GAME_GENRES -> ActivityCategory.GAMES to { r: Ranked -> Entity.Genre(GenreDomain.GAME, r.name) }
                OverviewTile.ARTISTS -> ActivityCategory.MUSIC to { r: Ranked -> Entity.Artist(r.id) }
                OverviewTile.TRACKS -> ActivityCategory.MUSIC to { r: Ranked -> Entity.Track(r.id) }
                OverviewTile.ALBUMS -> ActivityCategory.MUSIC to { r: Ranked -> Entity.Album(r.id) }
                OverviewTile.MUSIC_GENRES -> ActivityCategory.MUSIC to { r: Ranked -> Entity.Genre(GenreDomain.MUSIC, r.name) }
                OverviewTile.ANIME -> ActivityCategory.ANIME to { r: Ranked -> Entity.MalMedia(r.id) }
                OverviewTile.MANGA -> ActivityCategory.MANGA to { r: Ranked -> Entity.MalMedia(r.id) }
                OverviewTile.MOVIES -> ActivityCategory.MOVIES to null
                else -> ActivityCategory.STUDY to null
            }
            val value: (Ranked) -> String = when (t) {
                OverviewTile.ARTISTS -> { r -> Fmt.plural(r.count.toLong(), "трек", "трека", "треков") }
                OverviewTile.TRACKS, OverviewTile.ALBUMS -> { r -> Fmt.plural(r.count.toLong(), "раз", "раза", "раз") }
                OverviewTile.ANIME -> { r -> Fmt.plural(r.count.toLong(), "серия", "серии", "серий") }
                OverviewTile.MANGA -> { r -> Fmt.plural(r.count.toLong(), "глава", "главы", "глав") }
                else -> { r -> Fmt.hours(r.valueMs) }
            }
            SectionCard(t.title) { RankList(ranked(t, s).take(5), CategoryColors.of(category), onOpen = open?.let { o -> { r -> vm.nav.open(o(r)) } }, valueText = value) }
        }
    }
}

/** Реальное время и из чего оно сложилось: «только игры», «игры с музыкой», «только музыка»… */
@Composable
private fun TimeTile(d: Dashboard) {
    Column(Modifier.fillMaxWidth().padding(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(Fmt.hours(d.stats.totalTrackedMs), style = NumberStyle)
            val activeDays = d.stats.byDay.count { it.value > 0 }
            val peak = d.stats.peakDay?.let { " · пик — ${Fmt.date(it.first)} (${Fmt.hours(it.second)})" } ?: ""
            Text("отслежено за ${Fmt.plural(activeDays.toLong(), "день", "дня", "дней")}$peak", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        StateStrip(d.stats.byState)
    }
}

@Composable
private fun TimelineCard(d: Dashboard) {
    if (d.choice is PeriodChoice.Year) {
        val year = d.choice.year
        val bars = (1..12).map { m ->
            val states = d.stats.byMonthState[year * 100 + m].orEmpty()
            StackedBar(
                Fmt.monthsShort[m - 1],
                states.toList().sortedWith(compareBy(TimeSplit.order) { it.first }).map { (st, ms) -> BarSegment(CategoryColors.of(st), ms.toFloat(), Fmt.state(st)) },
                title = Fmt.monthKey(year * 100 + m),
            )
        }
        SectionCard("По месяцам") {
            StackedBarChart(bars, format = { Fmt.hours(it.toLong()) })
            d.stats.peakMonth?.let { EmptyHint("Самый насыщенный месяц — ${Fmt.monthKey(it.first)}: ${Fmt.hours(it.second)}") }
        }
    } else {
        val from = d.choice.period.startDate.epochDay
        val to = d.choice.period.endDateExclusive.epochDay
        val values = (from until to).map { (d.stats.byDay[it] ?: 0L) / 3_600_000f }
        SectionCard("По дням") {
            AreaChart(values, MaterialTheme.colorScheme.primary, pointLabel = { i ->
                "${Fmt.date(Calendar.fromEpochDay(from + i))} · ${Fmt.hours(d.stats.byDay[from + i] ?: 0L)}"
            })
            val best = d.stats.peakDay
            if (best != null) EmptyHint("Пик — ${Fmt.date(best.first)}, ${Fmt.hours(best.second)}")
            else EmptyHint(Calendar.fromEpochDay(from).let { "С ${Fmt.date(it)}" })
        }
    }
}

/** Число недель между первым и последним днём с данными: «Ритм недели» за год показывает среднюю неделю, а не сумму. */
internal fun weeksSpanned(days: Set<Long>): Double {
    if (days.isEmpty()) return 1.0
    return ((days.max() - days.min() + 1) / 7.0).coerceAtLeast(1.0)
}
