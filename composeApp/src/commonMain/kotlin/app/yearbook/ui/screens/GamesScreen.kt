package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import androidx.compose.material3.adaptive.navigation.NavigableListDetailPaneScaffold
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.SectionCard
import app.yearbook.ui.charts.BarSegment
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.charts.StackedBar
import app.yearbook.ui.charts.StackedBarChart
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle
import kotlinx.coroutines.launch

@Composable
fun GamesScreen(vm: AppViewModel) {
    val dashboard by vm.dashboard.collectAsState()
    val navigator = rememberListDetailPaneScaffoldNavigator<String>()
    val scope = rememberCoroutineScope()
    val games = dashboard?.stats?.topGames.orEmpty()
    val selected = navigator.currentDestination?.contentKey

    NavigableListDetailPaneScaffold(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                    PeriodBar(vm)
                    if (games.isEmpty()) EmptyHint("За этот период игр не найдено.")
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(games, key = { it.id }) { g ->
                            ListItem(
                                headlineContent = { Text(g.name) },
                                supportingContent = { Text(Fmt.plural(g.count.toLong(), "сессия", "сессии", "сессий")) },
                                trailingContent = { Text(Fmt.hours(g.valueMs), style = MaterialTheme.typography.labelLarge) },
                                colors = ListItemDefaults.colors(
                                    containerColor = if (g.id == selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background,
                                ),
                                modifier = Modifier.clickable { scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, g.id) } },
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        detailPane = {
            AnimatedPane {
                val id = selected
                if (id == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyHint("Выберите игру слева") }
                } else {
                    GameDetailPane(vm, id)
                }
            }
        },
    )
}

@Composable
private fun GameDetailPane(vm: AppViewModel, gameId: String) {
    val dashboard by vm.dashboard.collectAsState()
    val detail = remember(dashboard, gameId) { vm.gameDetail(gameId) } ?: return
    val soundtrack = dashboard?.stats?.soundtracks?.firstOrNull { it.gameId == gameId }
    val color = CategoryColors.of(ActivityCategory.GAMES)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(detail.title, style = MaterialTheme.typography.headlineMedium)
        Text(Fmt.hours(detail.totalMs), style = NumberStyle)
        Text(Fmt.plural(detail.sessions.toLong(), "сессия", "сессии", "сессий"), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (detail.byMonth.size > 1) {
            SectionCard("По месяцам") {
                StackedBarChart(detail.byMonth.map { (k, ms) -> StackedBar(Fmt.monthsShort[k % 100 - 1], listOf(BarSegment(color, ms.toFloat()))) })
            }
        }
        SectionCard("Источники") {
            detail.sources.forEach { (source, ms) ->
                Row(Modifier.fillMaxWidth()) {
                    Text(sourceName(source), modifier = Modifier.weight(1f))
                    Text(Fmt.hours(ms))
                }
            }
            EmptyHint("Одновременные сессии из разных источников не суммируются: общее время — их объединение.")
        }
        if (soundtrack != null) {
            SectionCard("Саундтрек ваших сессий") {
                Text("Музыка звучала ${Fmt.hours(soundtrack.overlapMs)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                RankList(soundtrack.artists, CategoryColors.of(ActivityCategory.MUSIC))
            }
        }
    }
}

private fun sourceName(s: String) = when (s) {
    "PROCESS" -> "Процесс на ПК"
    "STEAM_PRESENCE" -> "Статус Steam"
    "ANDROID_USAGE" -> "Android"
    else -> s
}
