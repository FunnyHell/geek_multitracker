package app.yearbook.ui.screens

import app.yearbook.ui.matches
import app.yearbook.ui.SortOption
import app.yearbook.ui.ListControls
import app.yearbook.ui.Entity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import app.yearbook.collector.mal.MalListItem
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.Ranked
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.MalRef
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.SectionCard
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle

@Composable
fun AnimeScreen(vm: AppViewModel, width: WidthClass) = MalScreen(vm, width, MediaKind.ANIME)

@Composable
fun MangaScreen(vm: AppViewModel, width: WidthClass) = MalScreen(vm, width, MediaKind.MANGA)

/** Телефон: аниме и манга — один пункт нижней панели с вкладками (иначе панель не помещается). */
@Composable
fun MediaScreen(vm: AppViewModel, width: WidthClass) {
    val sections by vm.sections.collectAsState()
    val tabs = sections.filter { it.visible && it.value in app.yearbook.ui.Sections.media }.map { it.value }.ifEmpty { return }
    var chosen by rememberSaveable { mutableStateOf(tabs.first()) }
    val tab = if (chosen in tabs) chosen else tabs.first()
    Column(Modifier.fillMaxSize()) {
        if (tabs.size > 1) SecondaryTabRow(selectedTabIndex = tabs.indexOf(tab)) {
            tabs.forEach { t -> Tab(selected = tab == t, onClick = { chosen = t }, text = { Text(t.title) }) }
        }
        when (tab) {
            app.yearbook.ui.Destination.MUSIC -> MusicScreen(vm, width)
            app.yearbook.ui.Destination.ANIME -> MalScreen(vm, width, MediaKind.ANIME)
            app.yearbook.ui.Destination.MANGA -> MalScreen(vm, width, MediaKind.MANGA)
            else -> MoviesScreen(vm, width)
        }
    }
}

@Composable
private fun MalScreen(vm: AppViewModel, width: WidthClass, kind: MediaKind) {
    val dashboard by vm.dashboard.collectAsState()
    val s = dashboard?.stats
    val anime = kind == MediaKind.ANIME
    val color = CategoryColors.of(if (anime) ActivityCategory.ANIME else ActivityCategory.MANGA)
    val items by (if (anime) vm.malAnime else vm.malManga).collectAsState()
    val nav = vm.nav
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodBar(vm)
        val count = if (anime) s?.animeEpisodes ?: 0 else s?.mangaChapters ?: 0
        if (s != null && count > 0) {
            Column {
                Text(Fmt.grouped(count.toLong()), style = NumberStyle)
                Text(
                    if (anime) "серий · ${Fmt.hours(s.animeEstimatedMs)} по длительности серий из MAL"
                    else "глав · ≈${Fmt.hours(s.mangaEstimatedMs)} (≈5 мин на главу)",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FunFactLine(dashboard?.facts, if (anime) "anime" else "manga")
            val top = if (anime) s.topAnime else s.topManga
            val genres = if (anime) s.animeGenres else s.mangaGenres
            val topCard = @Composable { m: Modifier ->
                SectionCard(if (anime) "Больше всего серий" else "Больше всего глав", m) {
                    RankList(top.take(10), color, onOpen = { vm.nav.open(Entity.MalMedia(it.id)) }) {
                        (if (anime) Fmt.plural(it.count.toLong(), "серия", "серии", "серий") else Fmt.plural(it.count.toLong(), "глава", "главы", "глав")) +
                            " · " + Fmt.hours(it.valueMs)
                    }
                }
            }
            val genreCard = @Composable { m: Modifier -> SectionCard("Жанры", m) { RankList(genres.take(10), color, onOpen = genreOpener(vm, if (anime) app.yearbook.domain.GenreDomain.ANIME else app.yearbook.domain.GenreDomain.MANGA)) } }
            if (width == WidthClass.COMPACT) {
                if (top.isNotEmpty()) topCard(Modifier.fillMaxWidth())
                if (genres.isNotEmpty()) genreCard(Modifier.fillMaxWidth())
            } else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (top.isNotEmpty()) topCard(Modifier.weight(1f))
                if (genres.isNotEmpty()) genreCard(Modifier.weight(1f))
            }
        } else if (items.isNotEmpty()) {
            EmptyHint(if (anime) "За этот период серий не отмечено." else "За этот период глав не отмечено.")
        }
        val readers = s?.mangaApps.orEmpty()
        if (!anime && readers.isNotEmpty()) {
            SectionCard("В читалках · ${Fmt.hours(readers.sumOf { it.valueMs })}") {
                EmptyHint("Реальное время в приложениях-читалках (отмечаются в настройках → «Приложения»).")
                RankList(readers, color)
            }
        }
        MalMergeBanner(vm)
        if (items.isEmpty()) {
            EmptyHint(
                "Список пуст. Найдите тайтл ниже и добавьте его — вход никуда не нужен. " +
                    "Если у вас есть список на MyAnimeList, войдите в настройках: он подтянется вместе с историей по датам.",
            )
        } else {
            MyList(vm, items, kind, color, onOpen = { nav.open(MalRef(kind, it.malId)) })
        }
        MalSearchCard(vm, kind, nav)
        Spacer(Modifier.height(24.dp))
    }
}

internal fun statusName(st: MalListStatus) = when (st) {
    MalListStatus.WATCHING -> "Смотрю"
    MalListStatus.READING -> "Читаю"
    MalListStatus.COMPLETED -> "Завершено"
    MalListStatus.ON_HOLD -> "Отложено"
    MalListStatus.DROPPED -> "Брошено"
    MalListStatus.PLAN_TO_WATCH, MalListStatus.PLAN_TO_READ -> "В планах"
}

@Composable
private fun MyList(vm: AppViewModel, items: List<MalListItem>, kind: MediaKind, color: androidx.compose.ui.graphics.Color, onOpen: (MalListItem) -> Unit) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    val inProgress = if (kind == MediaKind.ANIME) MalListStatus.WATCHING else MalListStatus.READING
    var query by rememberSaveable(kind) { mutableStateOf("") }
    val rk = if (kind == MediaKind.ANIME) app.yearbook.collector.RatedKind.ANIME else app.yearbook.collector.RatedKind.MANGA
    val ratings = rememberRatings(vm, rk)
    val sorts = remember(kind, ratings) {
        listOf(
            SortOption<MalListItem>("Недавние", compareByDescending { it.updatedAtMs }),
            SortOption("Название", compareBy { it.title.lowercase() }),
            SortOption("Оценка", compareByDescending { ratings[it.mediaId] ?: it.score }),
            SortOption("Время", compareByDescending { it.spentMs }),
            SortOption("Прогресс", compareByDescending { it.progress }),
        )
    }
    var sortLabel by rememberSaveable(kind) { mutableStateOf(sorts.first().label) }
    val sort = sorts.first { it.label == sortLabel }
    val groups = items.filter { matches(it.title, query) }.sortedWith(sort.comparator).groupBy { statusName(it.status) } +
        ("Все" to items.filter { matches(it.title, query) }.sortedWith(sort.comparator))
    val order = (listOf(statusName(inProgress), "Отложено", "В планах", "Завершено", "Брошено").filter { it in groups } + "Все")
    var selected by rememberSaveable(kind) { mutableStateOf(order.firstOrNull() ?: "") }
    if (selected !in groups && order.isNotEmpty()) selected = order.first()

    SectionCard("Мой список") {
        ListControls(query, { query = it }, sorts, sort, { sortLabel = it.label }, placeholder = "Найти в списке")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            order.forEach { g -> FilterChip(selected = g == selected, onClick = { selected = g }, label = { Text("$g · ${groups[g]!!.size}") }) }
        }
        val shownItems = groups[selected].orEmpty()
        Text(
            (if (kind == MediaKind.ANIME) "Просмотрено: " else "Прочитано: ≈") + Fmt.hours(shownItems.sumOf { it.spentMs }) +
                " · по всему списку " + Fmt.hours(items.sumOf { it.spentMs }),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        message?.let { Text(it, color = if (it.startsWith("Ошибка")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) }
        groups[selected].orEmpty().forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        item.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { onOpen(item) },
                    )
                    val unit = if (kind == MediaKind.ANIME) "сер." else "гл."
                    Text(
                        "${item.progress}${item.total?.let { " / $it" } ?: ""} $unit" +
                            (if (item.spentMs > 0) " · ${Fmt.hours(item.spentMs)}" else ""),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    item.total?.takeIf { it > 0 }?.let { total ->
                        LinearProgressIndicator(
                            progress = { (item.progress.toFloat() / total).coerceIn(0f, 1f) }, color = color,
                            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                        )
                    }
                }
                RatingButton(ratings[item.mediaId] ?: 0, { vm.rate(rk, item.mediaId, it) }, fallback = item.score, fallbackLabel = " MAL")
                if (item.status != MalListStatus.DROPPED) {
                    ProgressStepper(item.progress, item.total, enabled = busy == null) { n ->
                        busy = item.mediaId
                        scope.launch {
                            message = runCatching { vm.malSetProgress(item, n) }.getOrElse { "Ошибка: ${it.message}" }
                            busy = null
                        }
                    }
                }
            }
        }
    }
}

