package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.collector.movies.MovieDetails
import app.yearbook.collector.movies.TmdbHit
import app.yearbook.collector.movies.WatchItem
import app.yearbook.collector.movies.WatchStatus
import app.yearbook.domain.ActivityCategory
import app.yearbook.keys.ApiKey
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.ListControls
import app.yearbook.ui.theme.NumberStyle
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SearchHit
import app.yearbook.ui.SectionCard
import app.yearbook.ui.SortOption
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.matches
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.youtubeSearch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Счётчик изменений списка: раздел и страница фильма перечитывают список, когда он растёт. */
private val watchVersion = MutableStateFlow(0)

private suspend fun AppViewModel.watchWrite(block: () -> Unit) {
    withContext(Dispatchers.Default) { block() }
    watchVersion.value++ // статистика пересчитается сама: запись меняет вектор версий синхронизации
}

internal suspend fun AppViewModel.tmdbSearch(query: String): List<SearchHit> =
    if (!graph.tmdb.available) emptyList()
    else graph.tmdb.search(query).take(10).map {
        SearchHit(Entity.Movie(it.id, it.tv), it.title + (it.year?.let { y -> " ($y)" } ?: ""), if (it.tv) "Сериал · TMDB" else "Фильм · TMDB", it.posterUrl)
    }

// ---------------------------------------------------------------- Раздел

@Composable
fun MoviesScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val s = dashboard?.stats
    val color = CategoryColors.of(ActivityCategory.MOVIES)
    val version by watchVersion.collectAsState()
    var items by remember { mutableStateOf<List<WatchItem>?>(null) }
    LaunchedEffect(version) { items = withContext(Dispatchers.Default) { vm.graph.watchlist.all() } }
    var query by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf<WatchStatus?>(null) }
    val sorts = remember {
        listOf(
            SortOption<WatchItem>("Недавние", compareByDescending { it.lastWatched ?: 0 }),
            SortOption("Название", compareBy { it.title.lowercase() }),
            SortOption("Оценка", compareByDescending { it.score }),
            SortOption("Время", compareByDescending { it.watchedMinutes }),
            SortOption("Год", compareByDescending { it.year ?: 0 }),
        )
    }
    var sort by remember { mutableStateOf(sorts.first()) }
    var youtube by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodBar(vm)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!youtube, { youtube = false }, label = { Text("Фильмы и сериалы") })
            FilterChip(youtube, { youtube = true }, label = { Text("YouTube") })
        }
        if (youtube) {
            YouTubePanel(vm)
            return@Column
        }
        if (!vm.graph.tmdb.available) SectionCard("Нужен ключ TMDB") {
            EmptyHint("Фильмы и сериалы берутся из TMDB. Ключ бесплатный: Настройки → Фильмы и сериалы.")
        }
        if (s != null && s.watchedMs > 0) {
            Column {
                Text(Fmt.hours(s.watchedMs), style = NumberStyle)
                Text("за просмотром фильмов и сериалов", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            SectionCard("Что смотрел за период") {
                RankList(s.topWatched.take(10), color, onOpen = { r ->
                    items?.firstOrNull { it.id == r.id }?.let { vm.nav.open(Entity.Movie(it.tmdbId, it.tv)) }
                }) { Fmt.hours(it.valueMs) }
            }
        }
        val list = items
        if (list == null) Loading()
        else if (list.isEmpty()) {
            EmptyHint("Список пуст. Найдите фильм или сериал через общий поиск (значок лупы сверху) и отметьте его.")
            if (vm.graph.tmdb.available) Trending(vm)
        } else {
            ListControls(query, { query = it }, sorts, sort, { sort = it }, placeholder = "Поиск в моём списке")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(status == null, { status = null }, label = { Text("Все · ${list.size}") })
                WatchStatus.entries.forEach { st ->
                    val n = list.count { it.status == st }
                    if (n > 0) FilterChip(status == st, { status = st }, label = { Text("${st.title} · $n") })
                }
            }
            list.filter { (status == null || it.status == status) && matches(it.title + " " + it.originalTitle.orEmpty(), query) }
                .sortedWith(sort.comparator)
                .forEach { WatchRow(vm, it) }
        }
    }
}

@Composable
private fun WatchRow(vm: AppViewModel, w: WatchItem) {
    val scope = rememberCoroutineScope()
    Row(
        Modifier.fillMaxWidth().clickable { vm.nav.open(Entity.Movie(w.tmdbId, w.tv)) }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteImage(vm, w.posterUrl, w.title, Modifier.width(48.dp).aspectRatio(2f / 3f), RoundedCornerShape(4.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(w.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                listOfNotNull(
                    if (w.tv) "Сериал" else "Фильм", w.year?.toString(), w.status.title,
                    w.score.takeIf { it > 0 }?.let { "★ $it" },
                    w.watchedMinutes.takeIf { it > 0 }?.let { Fmt.hours(it * 60_000) },
                ).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val total = w.episodesTotal
            if (w.tv && total != null && total > 0) {
                LinearProgressIndicator({ w.episodesWatched.toFloat() / total }, Modifier.fillMaxWidth().padding(top = 4.dp))
            }
        }
        if (w.tv && w.status != WatchStatus.COMPLETED) {
            TextButton(onClick = { scope.launch { vm.watchWrite { vm.graph.watchlist.markWatched(w, 1) } } }) {
                Text("+1 · ${w.episodesWatched}/${w.episodesTotal ?: "?"}")
            }
        }
    }
}

@Composable
private fun Trending(vm: AppViewModel) {
    var hits by remember { mutableStateOf<List<TmdbHit>>(emptyList()) }
    LaunchedEffect(Unit) { hits = runCatching { vm.graph.tmdb.trending() }.getOrDefault(emptyList()) }
    if (hits.isNotEmpty()) SectionCard("Популярное на этой неделе") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            hits.forEach { h ->
                Column(Modifier.width(110.dp).clickable { vm.nav.open(Entity.Movie(h.id, h.tv)) }) {
                    RemoteImage(vm, h.posterUrl, h.title, Modifier.width(110.dp).aspectRatio(2f / 3f), RoundedCornerShape(6.dp))
                    Text(h.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Страница

@Composable
fun MoviePage(vm: AppViewModel, e: Entity.Movie, width: WidthClass) {
    val scope = rememberCoroutineScope()
    var d by remember(e) { mutableStateOf<MovieDetails?>(null) }
    var error by remember(e) { mutableStateOf<String?>(null) }
    val version by watchVersion.collectAsState()
    var mine by remember(e) { mutableStateOf<WatchItem?>(null) }
    LaunchedEffect(e) { runCatching { vm.graph.tmdb.details(e.tmdbId, e.tv) }.onSuccess { d = it; if (it == null) error = "не найдено" }.onFailure { error = it.message } }
    LaunchedEffect(e, version) { mine = withContext(Dispatchers.Default) { vm.graph.watchlist.find(e.tmdbId, e.tv) } }
    EntityScaffold(vm, if (e.tv) "Сериал" else "Фильм") {
        val m = d
        if (m == null) {
            error?.let { EmptyHint("TMDB: $it") } ?: Loading()
            return@EntityScaffold
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val info: @Composable () -> Unit = {
                Text(m.title + (m.year?.let { " ($it)" } ?: ""), style = MaterialTheme.typography.headlineMedium)
                m.originalTitle?.takeIf { it != m.title }?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                m.tagline?.let { Text("«$it»", style = MaterialTheme.typography.bodyMedium) }
                Facts(
                    listOfNotNull(
                        m.rating?.let { "Рейтинг TMDB" to "★ ${(it * 10).toInt() / 10.0} (${Fmt.grouped(m.votes ?: 0)})" },
                        m.genres.takeIf { it.isNotEmpty() }?.let { "Жанр" to it.joinToString(", ") },
                        m.releaseDate?.let { (if (m.tv) "Первая серия" else "Премьера") to it },
                        m.endDate?.let { "Последняя серия" to it },
                        m.status?.let { "Статус" to it },
                        m.runtimeMin?.let { (if (m.tv) "Серия" else "Длительность") to Fmt.hours(it * 60_000L) },
                        m.episodes?.let { "Серий" to "$it · сезонов ${m.seasons.size}" },
                        m.countries.takeIf { it.isNotEmpty() }?.let { "Страна" to it.joinToString(", ") },
                        m.directors.takeIf { it.isNotEmpty() }?.let { (if (m.tv) "Создатели" else "Режиссёр") to it.joinToString(", ") },
                        m.providers.takeIf { it.isNotEmpty() }?.let { "Где смотреть" to it.joinToString(", ") },
                    ),
                )
            }
            if (width == WidthClass.COMPACT) {
                RemoteImage(vm, m.posterUrl, m.title, Modifier.fillMaxWidth(0.6f).aspectRatio(2f / 3f).align(Alignment.CenterHorizontally), RoundedCornerShape(12.dp))
                info()
            } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                RemoteImage(vm, m.posterUrl, m.title, Modifier.width(240.dp).aspectRatio(2f / 3f), RoundedCornerShape(12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { info() }
            }
            MyWatchCard(vm, m, mine) { block -> scope.launch { vm.watchWrite(block) } }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.platform.openUrl(m.trailerUrl ?: youtubeSearch("${m.title} трейлер")) }) { Text("Трейлер ↗") }
                OutlinedButton(onClick = { vm.platform.openUrl("https://www.themoviedb.org/${if (m.tv) "tv" else "movie"}/${m.id}") }) { Text("TMDB ↗") }
                m.imdbId?.let { OutlinedButton(onClick = { vm.platform.openUrl("https://www.imdb.com/title/$it/") }) { Text("IMDb ↗") } }
                OutlinedButton(onClick = { vm.platform.openUrl("https://www.kinopoisk.ru/index.php?kp_query=" + Fmt.urlEncode(m.title + " " + (m.year ?: ""))) }) { Text("Кинопоиск ↗") }
                m.homepage?.let { OutlinedButton(onClick = { vm.platform.openUrl(it) }) { Text("Сайт ↗") } }
            }
            m.overview?.let { SectionCard("Описание") { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            if (m.tv && m.seasons.isNotEmpty()) SectionCard("Сезоны") {
                m.seasons.forEach { s ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                        Text(s.name, modifier = Modifier.weight(1f))
                        Text("${s.episodes} сер." + (s.airDate?.let { " · ${it.take(4)}" } ?: ""), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (m.cast.isNotEmpty()) SectionCard("В ролях") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    m.cast.forEach { p ->
                        Column(Modifier.width(96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            RemoteImage(vm, p.photoUrl, p.name, Modifier.size(72.dp), CircleShape)
                            Text(p.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            p.role?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2) }
                        }
                    }
                }
            }
            EmptyHint("Данные: TMDB. Этот продукт использует API TMDB, но не одобрен и не сертифицирован TMDB.")
        }
    }
}

@Composable
private fun MyWatchCard(vm: AppViewModel, m: MovieDetails, mine: WatchItem?, write: (() -> Unit) -> Unit) {
    val list = vm.graph.watchlist
    SectionCard("Мой список") {
        if (mine == null) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    write {
                        list.save(m, if (m.tv) WatchStatus.WATCHING else WatchStatus.COMPLETED)
                        if (!m.tv) list.find(m.id, false)?.let { list.markWatched(it) }
                    }
                }) { Text(if (m.tv) "Смотрю" else "Посмотрел") }
                OutlinedButton(onClick = { write { list.save(m, WatchStatus.PLANNED) } }) { Text("В планы") }
            }
            return@SectionCard
        }
        var statusOpen by remember { mutableStateOf(false) }
        var scoreOpen by remember { mutableStateOf(false) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            androidx.compose.foundation.layout.Box {
                AssistChip(onClick = { statusOpen = true }, label = { Text(mine.status.title + " ▾") })
                DropdownMenu(statusOpen, { statusOpen = false }) {
                    WatchStatus.entries.forEach { st -> DropdownMenuItem(text = { Text(st.title) }, onClick = { statusOpen = false; write { list.setStatus(mine, st) } }) }
                    DropdownMenuItem(text = { Text("Убрать из списка") }, onClick = { statusOpen = false; write { list.remove(mine) } })
                }
            }
            androidx.compose.foundation.layout.Box {
                AssistChip(onClick = { scoreOpen = true }, label = { Text(if (mine.score > 0) "★ ${mine.score}" else "Оценить") })
                DropdownMenu(scoreOpen, { scoreOpen = false }) {
                    (10 downTo 1).forEach { n -> DropdownMenuItem(text = { Text("★ $n") }, onClick = { scoreOpen = false; write { list.setScore(mine, n) } }) }
                }
            }
            if (m.tv) {
                Button(onClick = { write { list.markWatched(mine, 1) } }) { Text("+1 серия") }
                m.seasons.firstOrNull { s ->
                    m.seasons.filter { it.number < s.number }.sumOf { it.episodes } >= mine.episodesWatched && s.episodes > 0
                }?.let { s ->
                    val before = m.seasons.filter { it.number < s.number }.sumOf { it.episodes }
                    val left = before + s.episodes - mine.episodesWatched
                    if (left > 1) OutlinedButton(onClick = { write { list.markWatched(mine, left) } }) { Text("Досмотрел ${s.name.lowercase()} (+$left)") }
                }
            } else {
                OutlinedButton(onClick = { write { list.markWatched(mine) } }) { Text("Пересмотрел") }
            }
            TextButton(onClick = { write { list.undoLast(mine) } }) { Text("Отменить последнюю отметку") }
        }
        Facts(
            listOfNotNull(
                ("Серий просмотрено" to "${mine.episodesWatched} из ${mine.episodesTotal ?: "?"}").takeIf { m.tv },
                "Потрачено времени" to Fmt.hours(mine.watchedMinutes * 60_000),
            ),
        )
        EmptyHint("Время считается по длительности фильма или серии из TMDB и попадает в статистику в момент отметки.")
    }
}

// ---------------------------------------------------------------- Настройки

@Composable
fun TmdbCard(vm: AppViewModel, secretField: @Composable (key: String, label: String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SectionCard("Фильмы и сериалы (TMDB)") {
        val source = vm.graph.keys.source(ApiKey.TMDB)
        EmptyHint(source?.let { "Ключ: $it. Раздел «Кино» работает." } ?: "Ключа нет — раздел «Кино» не сможет искать фильмы.")
        if (!open) {
            TextButton(onClick = { open = true }) { Text(if (source == null) "Настроить" else "Указать свой ключ") }
            return@SectionCard
        }
        Step(1, "Зарегистрируйтесь на themoviedb.org (бесплатно)")
        LinkButton(vm, "Настройки API TMDB", "https://www.themoviedb.org/settings/api")
        Step(2, "Create → Developer, тип «Personal», любое описание")
        Step(3, "Скопируйте «API Key» (короткий) или «API Read Access Token» (длинный) — подойдёт любой")
        secretField(ApiKey.TMDB.vaultKey, "TMDB API key")
        StatusMessage("Свой ключ важнее встроенного. Позже ключи будут выдаваться сервером.")
    }
}
