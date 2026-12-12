package app.yearbook.ui.screens

import app.yearbook.analytics.Ranked
import app.yearbook.ui.matches
import app.yearbook.ui.SortOption
import app.yearbook.ui.ListControls
import androidx.compose.material3.FilterChip
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import app.yearbook.ui.theme.NumberStyle
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import app.yearbook.ui.AdaptiveListDetail
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import app.yearbook.sql.queryOne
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
    val allTime by vm.allTimeGames.collectAsState()
    var showAllTime by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val ratings = rememberRatings(vm, app.yearbook.collector.RatedKind.GAME)
    val sorts = remember(ratings) {
        listOf(
            SortOption<Ranked>("Время", compareByDescending { it.valueMs }),
            SortOption("Название", compareBy { it.name.lowercase() }),
            SortOption("Сессии", compareByDescending { it.count }),
            SortOption("Оценка", compareByDescending<Ranked> { ratings[it.id] ?: 0 }.thenByDescending { it.valueMs }),
        )
    }
    var sortLabel by rememberSaveable { mutableStateOf(sorts.first().label) }
    val sort = sorts.first { it.label == sortLabel }
    val games = (if (showAllTime) allTime else dashboard?.stats?.topGames.orEmpty()).filter { matches(it.name, query) }.sortedWith(sort.comparator)
    val selected = navigator.currentDestination?.contentKey

    AdaptiveListDetail(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                // Контейнер панелей при открытии отдаёт фокус первому, кто его примет. Без focusable() это поле поиска,
                // и на телефоне сразу всплывает клавиатура.
                Column(Modifier.fillMaxSize().focusable().padding(horizontal = 12.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                        FilterChip(selected = !showAllTime, onClick = { showAllTime = false }, label = { Text("За период") })
                        FilterChip(selected = showAllTime, onClick = { showAllTime = true }, label = { Text("За всё время") })
                    }
                    if (showAllTime) {
                        Text(Fmt.hours(allTime.sumOf { it.valueMs }), style = NumberStyle)
                        Text(
                            "${Fmt.plural(allTime.size.toLong(), "игра", "игры", "игр")} · Steam считает и время до установки Yearbook",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else PeriodBar(vm)
                    val gacha by vm.gachaEnabled.collectAsState()
                    androidx.compose.foundation.layout.Row {
                        val live by vm.platform.deadlockMatch.collectAsState()
                        val noCondebug by vm.platform.deadlockNoCondebug.collectAsState()
                        TextButton(onClick = { vm.nav.open(app.yearbook.ui.Entity.Deadlock) }) {
                            Text(
                                when {
                                    live?.ended == false -> "● Deadlock: идёт матч →"
                                    noCondebug -> "Deadlock: нет -condebug, live не виден →"
                                    else -> "Deadlock: статистика →"
                                },
                            )
                        }
                        if (gacha) TextButton(onClick = { vm.nav.open(app.yearbook.ui.Entity.Gacha) }) { Text("Крутки →") }
                    }
                    ListControls(query, { query = it }, sorts, sort, { sortLabel = it.label }, placeholder = "Найти игру", modifier = Modifier.padding(vertical = 4.dp))
                    if (games.isEmpty()) EmptyHint(if (showAllTime) "Игр пока нет. Подключите Steam в настройках." else "За этот период игр не найдено.")
                    LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                        items(games, key = { it.id }) { g ->
                            ListItem(
                                headlineContent = { Text(g.name + (ratings[g.id]?.let { "  ★ $it" } ?: "")) },
                                supportingContent = { if (g.count > 0) Text(Fmt.plural(g.count.toLong(), "сессия", "сессии", "сессий")) },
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
internal fun GameDetailPane(vm: AppViewModel, gameId: String) {
    val dashboard by vm.dashboard.collectAsState()
    val allTime by vm.allTimeGames.collectAsState()
    val lifetime = allTime.firstOrNull { it.id == gameId }
    val detail = remember(dashboard, gameId) { vm.gameDetail(gameId) }
    if (detail == null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(lifetime?.name ?: "", style = MaterialTheme.typography.headlineMedium)
            GameRating(vm, gameId)
            lifetime?.let { Text(Fmt.hours(it.valueMs), style = NumberStyle); Text("за всё время", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            EmptyHint("В выбранном периоде сессий нет.")
            DeadlockLink(vm, gameId)
            GameInfoSection(vm, gameId)
        }
        return
    }
    val soundtrack = dashboard?.stats?.soundtracks?.firstOrNull { it.gameId == gameId }
    val color = CategoryColors.of(ActivityCategory.GAMES)
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(detail.title, style = MaterialTheme.typography.headlineMedium)
        GameRating(vm, gameId)
        Text(Fmt.hours(detail.totalMs), style = NumberStyle)
        Text(Fmt.plural(detail.sessions.toLong(), "сессия", "сессии", "сессий") + " за период", color = MaterialTheme.colorScheme.onSurfaceVariant)
        lifetime?.let { Text("За всё время: ${Fmt.hours(it.valueMs)}", style = MaterialTheme.typography.titleMedium) }
        DeadlockLink(vm, gameId)
        GameInfoSection(vm, gameId)
        if (detail.byMonth.size > 1) {
            SectionCard("По месяцам") {
                StackedBarChart(detail.byMonth.map { (k, ms) -> StackedBar(Fmt.monthsShort[k % 100 - 1], listOf(BarSegment(color, ms.toFloat())), title = Fmt.monthKey(k)) }, format = { Fmt.hours(it.toLong()) })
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
                RankList(soundtrack.artists, CategoryColors.of(ActivityCategory.MUSIC), onOpen = { vm.nav.open(app.yearbook.ui.Entity.Artist(it.id)) })
            }
        }
    }
}

@Composable
private fun GameRating(vm: AppViewModel, gameId: String) {
    val ratings = rememberRatings(vm, app.yearbook.collector.RatedKind.GAME)
    androidx.compose.foundation.layout.Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Моя оценка", style = MaterialTheme.typography.bodyMedium)
        RatingButton(ratings[gameId] ?: 0, { vm.rate(app.yearbook.collector.RatedKind.GAME, gameId, it) })
    }
}

private fun sourceName(s: String) = when (s) {
    "PROCESS" -> "Процесс на ПК"
    "STEAM_PRESENCE" -> "Статус Steam"
    "ANDROID_USAGE" -> "Android"
    else -> s
}


/** Steam AppID Deadlock. */
private const val DEADLOCK_APP_ID = 1422450L

/** На странице Deadlock — переход к подробной статистике матчей. */
@Composable
private fun DeadlockLink(vm: AppViewModel, gameId: String) {
    val isDeadlock = remember(gameId) {
        vm.graph.sql.queryOne("SELECT steam_app_id, normalized_title FROM game WHERE id = ?", listOf(gameId)) {
            it.long(0) == DEADLOCK_APP_ID || it.string(1) == "deadlock"
        } == true
    }
    if (!isDeadlock) return
    val live by vm.platform.deadlockMatch.collectAsState()
    androidx.compose.material3.FilledTonalButton(onClick = { vm.nav.open(app.yearbook.ui.Entity.Deadlock) }) {
        Text(if (live?.ended == false) "● Идёт матч — открыть live и статистику" else "Статистика матчей: винрейт, герои, напарники →")
    }
}
