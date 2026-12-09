package app.yearbook.ui.screens

import app.yearbook.ui.Entity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Dashboard
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.PeriodChoice
import app.yearbook.ui.SectionCard
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.AreaChart
import app.yearbook.ui.charts.BarSegment
import app.yearbook.ui.charts.DonutChart
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.charts.Slice
import app.yearbook.ui.charts.StackedBar
import app.yearbook.ui.charts.StackedBarChart
import app.yearbook.ui.charts.WeekHourHeatmap
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle

@Composable
fun OverviewScreen(vm: AppViewModel, width: WidthClass, onOpenSettings: () -> Unit) {
    val dashboard by vm.dashboard.collectAsState()
    val d = dashboard
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        PeriodBar(vm, onOpenSettings = onOpenSettings.takeIf { width == WidthClass.COMPACT })
        if (d == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        if (d.stats.totalTrackedMs == 0L) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Пока пусто", style = MaterialTheme.typography.headlineMedium)
                EmptyHint("Подключите Steam, Spotify или MyAnimeList в настройках, запустите таймер привычки — и здесь появится статистика.")
                Button(onClick = onOpenSettings) { Text("Открыть настройки") }
            }
            return@Column
        }
        // Колонки по ширине: 1 на телефоне, 2–3 на планшете, 3–4 на широком окне.
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = if (width == WidthClass.COMPACT) 280.dp else 340.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) { Headline(d) }
            item { CategoryCard(d) }
            item(span = { GridItemSpan(if (maxLineSpan >= 2) 2 else 1) }) { TimelineCard(d) }
            item { SectionCard("Ритм недели") { WeekHourHeatmap(d.stats.heatmap, MaterialTheme.colorScheme.primary, breakdown = d.stats.heatmapByCategory, weeks = weeksSpanned(d.stats.byDay.keys)) } }
            if (d.stats.topGames.isNotEmpty()) item {
                SectionCard("Игры") { RankList(d.stats.topGames.take(5), CategoryColors.of(ActivityCategory.GAMES), onOpen = { vm.nav.open(Entity.Game(it.id)) }) }
            }
            if (d.stats.topArtists.isNotEmpty()) item {
                SectionCard("Артисты") {
                    RankList(d.stats.topArtists.take(5), CategoryColors.of(ActivityCategory.MUSIC), onOpen = { vm.nav.open(Entity.Artist(it.id)) }) { Fmt.plural(it.count.toLong(), "трек", "трека", "треков") }
                }
            }
            if (d.stats.topAnime.isNotEmpty()) item {
                SectionCard("Аниме") {
                    RankList(d.stats.topAnime.take(5), CategoryColors.of(ActivityCategory.ANIME), onOpen = { vm.nav.open(Entity.MalMedia(it.id)) }) { Fmt.plural(it.count.toLong(), "серия", "серии", "серий") }
                }
            }
            if (d.stats.habits.isNotEmpty()) item {
                SectionCard("Привычки") { RankList(d.stats.habits.take(5), CategoryColors.of(ActivityCategory.STUDY)) }
            }
            if (d.stats.unattributedSteamMs > 0) item {
                SectionCard("Steam вне трекера") {
                    Text(Fmt.hours(d.stats.unattributedSteamMs), style = MaterialTheme.typography.headlineMedium)
                    EmptyHint("Рост playtime в Steam сверх найденных сессий — игра на устройствах без коллектора (например, Steam Deck).")
                }
            }
            d.facts.take(2).forEach { f ->
                item { SectionCard("А знаете ли вы") { Text(f.text, style = MaterialTheme.typography.bodyLarge) } }
            }
        }
    }
}

@Composable
private fun Headline(d: Dashboard) {
    Column(Modifier.padding(vertical = 8.dp)) {
        Text(Fmt.hours(d.stats.totalTrackedMs), style = NumberStyle)
        val activeDays = d.stats.byDay.count { it.value > 0 }
        val peak = d.stats.peakDay?.let { " · пик — ${Fmt.date(it.first)} (${Fmt.hours(it.second)})" } ?: ""
        Text("отслежено за ${Fmt.plural(activeDays.toLong(), "день", "дня", "дней")}$peak", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CategoryCard(d: Dashboard) {
    val slices = d.stats.totalsByCategory.filterValues { it > 0 }.toList().sortedByDescending { it.second }
        .map { (c, ms) -> Slice(Fmt.category(c), CategoryColors.of(c), ms.toFloat(), Fmt.hours(ms)) }
    SectionCard("Куда ушло время") {
        DonutChart(slices, Fmt.hoursShort(d.stats.totalTrackedMs), "всего")
        EmptyHint("Музыка на фоне учитывается в своей категории, но не удваивает общее время.")
    }
}

@Composable
private fun TimelineCard(d: Dashboard) {
    if (d.choice is PeriodChoice.Year) {
        val year = d.choice.year
        val bars = (1..12).map { m ->
            val byCat = d.stats.byMonth[year * 100 + m].orEmpty()
            StackedBar(Fmt.monthsShort[m - 1], ActivityCategory.entries.mapNotNull { c ->
                byCat[c]?.let { BarSegment(CategoryColors.of(c), it.toFloat(), Fmt.category(c)) }
            }, title = Fmt.monthKey(year * 100 + m))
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
