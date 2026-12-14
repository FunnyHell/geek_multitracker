package app.yearbook.ui.screens

import app.yearbook.analytics.Ranked
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import app.yearbook.collector.GameStatus
import app.yearbook.collector.RatedKind
import app.yearbook.ui.AppIcons
import app.yearbook.ui.Destination
import app.yearbook.ui.Entity
import app.yearbook.ui.FilterMenu
import app.yearbook.ui.FilterOption
import app.yearbook.ui.FilterRow
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.TopActions
import app.yearbook.ui.gameSourceName
import androidx.compose.foundation.lazy.grid.items as gridItems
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
import kotlinx.coroutines.launch

/** Игры, в которые провели меньше этого, свёрнуты в конце списка: случайные запуски, проверки, лаунчеры. */
private const val SHORT_MS = 15 * 60_000L

private const val KEY_GAMES_VIEW = "ui.games.list"

private fun platformName(p: String) = when (p) {
    "PC" -> "ПК"
    "STEAM_DECK" -> "Steam Deck"
    "ANDROID" -> "Android"
    "SWITCH" -> "Switch"
    "WII" -> "Wii"
    "GAMECUBE" -> "GameCube"
    "OTHER" -> "Другое"
    else -> p
}

/** Что показать в «Играх»: общее для сетки и списка. */
private class GameList(val main: List<Ranked>, val short: List<Ranked>)

/** Игры: сетка обложек или список, фильтры и свёрнутые короткие запуски. Сетка открывает страницу игры, список — панель рядом. */
@Composable
fun GamesScreen(vm: AppViewModel) {
    val dashboard by vm.dashboard.collectAsState()
    val allTime by vm.allTimeGames.collectAsState()
    var showAllTime by rememberSaveable { mutableStateOf(false) }
    var asList by rememberSaveable { mutableStateOf(vm.setting(KEY_GAMES_VIEW) == "1") }
    var query by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var platform by rememberSaveable { mutableStateOf<String?>(null) }
    // 0 — «без статуса», иначе GameStatus.code.
    var status by rememberSaveable { mutableStateOf<Int?>(null) }
    var showShort by rememberSaveable { mutableStateOf(false) }
    val ratings = rememberRatings(vm, RatedKind.GAME)
    val statuses = rememberRatings(vm, RatedKind.GAME_STATUS)
    val version by vm.dataVersion.collectAsState()
    val platforms = remember(version) { vm.gamePlatforms() }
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
    val genresOf = dashboard?.data?.gameGenres.orEmpty()
    val base = if (showAllTime) allTime else dashboard?.stats?.topGames.orEmpty()
    val genres = remember(base, genresOf) {
        base.flatMap { genresOf[it.id].orEmpty() }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }.map { (g, n) -> FilterOption(g, "$g · $n") }
    }
    val platformOptions = remember(base, platforms) { base.mapNotNull { platforms[it.id] }.distinct().sorted().map { FilterOption(it, platformName(it)) } }
    val shown = remember(base, query, genre, platform, status, statuses, sort, genresOf, platforms) {
        val fit = base.filter { g ->
            matches(g.name, query) && (genre == null || genre in genresOf[g.id].orEmpty()) &&
                (platform == null || platforms[g.id] == platform) && (status == null || (statuses[g.id] ?: 0) == status)
        }.sortedWith(sort.comparator)
        // Ищут конкретную игру — сворачивать нечего.
        val (short, main) = if (query.isNotBlank()) emptyList<Ranked>() to fit else fit.partition { it.valueMs < SHORT_MS }
        if (main.isEmpty()) GameList(short, emptyList()) else GameList(main, short)
    }

    val header = @Composable {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                FilterChip(selected = !showAllTime, onClick = { showAllTime = false }, label = { Text("За период") })
                Spacer(Modifier.width(6.dp))
                FilterChip(selected = showAllTime, onClick = { showAllTime = true }, label = { Text("За всё время") })
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { asList = !asList; vm.saveSetting(KEY_GAMES_VIEW, if (asList) "1" else null) }) {
                    Icon(if (asList) AppIcons.Grid else AppIcons.Rows, if (asList) "Показать обложками" else "Показать списком")
                }
                if (showAllTime) TopActions()
            }
            if (showAllTime) {
                Text(Fmt.hours(allTime.sumOf { it.valueMs }), style = NumberStyle)
                Text(
                    "${Fmt.plural(allTime.size.toLong(), "игра", "игры", "игр")} · Steam считает и время до установки Yearbook",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else PeriodBar(vm)
            GameLinks(vm)
            ListControls(query, { query = it }, sorts, sort, { sortLabel = it.label }, placeholder = "Найти игру", modifier = Modifier.padding(vertical = 4.dp))
            FilterRow(Modifier.padding(bottom = 4.dp)) {
                FilterMenu("Жанр", genres, genre) { genre = it }
                if (platformOptions.size > 1 || platform != null) FilterMenu("Платформа", platformOptions, platform) { platform = it }
                FilterMenu("Статус", GameStatus.entries.map { FilterOption(it.code, it.title) } + FilterOption(0, "Без статуса"), status) { status = it }
            }
            if (shown.main.isEmpty()) EmptyHint(
                when {
                    base.isNotEmpty() -> "Под эти фильтры ничего не подошло."
                    showAllTime -> "Игр пока нет. Подключите Steam в настройках."
                    else -> "За этот период игр не найдено."
                },
            )
        }
    }
    val shortRow = @Composable {
        TextButton(onClick = { showShort = !showShort }) {
            Text((if (showShort) "Свернуть короткие запуски" else "Короткие запуски") + " · ${shown.short.size}")
        }
    }
    val games = shown.main + if (showShort) shown.short else emptyList()
    if (!asList) LazyVerticalGrid(
        columns = GridCells.Adaptive(132.dp),
        modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp),
        contentPadding = PaddingValues(bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
        gridItems(games, key = { it.id }) { g -> GameCard(vm, g, ratings[g.id], GameStatus.of(statuses[g.id])) { vm.nav.open(Entity.Game(g.id)) } }
        if (shown.short.isNotEmpty()) item(key = "short", span = { GridItemSpan(maxLineSpan) }) { Row { shortRow() } }
    } else GameListPane(vm, games, ratings, statuses, header, shortRow.takeIf { shown.short.isNotEmpty() })
}

/** Обложка, название, время; в углу — своя оценка и статус. */
@Composable
private fun GameCard(vm: AppViewModel, g: Ranked, rating: Int?, status: GameStatus?, onOpen: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(10.dp)).clickable(onClick = onOpen), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f)) {
            RemoteImage(vm, g.imageUrl, g.name, Modifier.fillMaxSize(), RoundedCornerShape(10.dp)) {
                // Без обложки (старые и не-Steam игры) карточка не должна быть пустым прямоугольником.
                Text(g.name, Modifier.align(Alignment.Center).padding(10.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall, maxLines = 5, overflow = TextOverflow.Ellipsis)
            }
            val badge = listOfNotNull(rating?.let { "★ $it" }, status?.title).joinToString(" · ")
            if (badge.isNotEmpty()) Surface(
                Modifier.align(Alignment.BottomStart).padding(6.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f), shape = RoundedCornerShape(6.dp),
            ) { Text(badge, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1) }
        }
        Column(Modifier.padding(horizontal = 2.dp).padding(bottom = 4.dp)) {
            Text(g.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(Fmt.hours(g.valueMs), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Переходы к Deadlock и, если раздел включён, к круткам (на телефоне его нет в нижней панели). */
@Composable
private fun GameLinks(vm: AppViewModel) {
    val sections by vm.sections.collectAsState()
    val live by vm.platform.deadlockMatch.collectAsState()
    val noCondebug by vm.platform.deadlockNoCondebug.collectAsState()
    Row {
        TextButton(onClick = { vm.nav.open(Entity.Deadlock) }) {
            Text(
                when {
                    live?.ended == false -> "● Deadlock: идёт матч →"
                    noCondebug -> "Deadlock: нет -condebug, live не виден →"
                    else -> "Deadlock: статистика →"
                },
            )
        }
        if (sections.any { it.value == Destination.GACHA && it.visible }) TextButton(onClick = { vm.nav.open(Entity.Gacha) }) { Text("Крутки →") }
    }
}

@Composable
private fun GameListPane(
    vm: AppViewModel, games: List<Ranked>, ratings: Map<String, Int>, statuses: Map<String, Int>,
    header: @Composable () -> Unit, shortRow: (@Composable () -> Unit)?,
) {
    val navigator = rememberListDetailPaneScaffoldNavigator<String>()
    val scope = rememberCoroutineScope()
    val selected = navigator.currentDestination?.contentKey
    AdaptiveListDetail(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                // Контейнер панелей при открытии отдаёт фокус первому, кто его примет. Без focusable() это поле поиска,
                // и на телефоне сразу всплывает клавиатура.
                LazyColumn(Modifier.fillMaxSize().focusable().padding(horizontal = 12.dp), contentPadding = PaddingValues(bottom = 24.dp)) {
                    item(key = "header") { header() }
                    items(games, key = { it.id }) { g ->
                        ListItem(
                            headlineContent = { Text(g.name + (ratings[g.id]?.let { "  ★ $it" } ?: "")) },
                            supportingContent = {
                                val text = listOfNotNull(
                                    g.count.takeIf { it > 0 }?.let { Fmt.plural(it.toLong(), "сессия", "сессии", "сессий") }, GameStatus.of(statuses[g.id])?.title,
                                ).joinToString(" · ")
                                if (text.isNotEmpty()) Text(text)
                            },
                            trailingContent = { Text(Fmt.hours(g.valueMs), style = MaterialTheme.typography.labelLarge) },
                            colors = ListItemDefaults.colors(
                                containerColor = if (g.id == selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background,
                            ),
                            modifier = Modifier.clickable { scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, g.id) } },
                        )
                        HorizontalDivider()
                    }
                    shortRow?.let { item(key = "short") { Row { it() } } }
                }
            }
        },
        detailPane = {
            AnimatedPane {
                if (selected == null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyHint("Выберите игру слева") }
                else GameDetailPane(vm, selected)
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
                    Text(gameSourceName(source), modifier = Modifier.weight(1f))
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
        RatingButton(ratings[gameId] ?: 0, { vm.rate(RatedKind.GAME, gameId, it) })
        StatusButton(GameStatus.of(rememberRatings(vm, RatedKind.GAME_STATUS)[gameId])) { vm.rate(RatedKind.GAME_STATUS, gameId, it?.code ?: 0) }
    }
}

/** Статус игры: «Играю», «Пройдена»… */
@Composable
private fun StatusButton(status: GameStatus?, onSet: (GameStatus?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AssistChip(onClick = { open = true }, label = { Text(status?.title ?: "Статус") })
        DropdownMenu(open, { open = false }) {
            GameStatus.entries.forEach { st -> DropdownMenuItem(text = { Text(st.title + if (st == status) "  ✓" else "") }, onClick = { open = false; onSet(st) }) }
            if (status != null) DropdownMenuItem(text = { Text("Убрать статус") }, onClick = { open = false; onSet(null) })
        }
    }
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
