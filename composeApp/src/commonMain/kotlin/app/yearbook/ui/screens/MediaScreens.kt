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

private fun plays(r: Ranked) = Fmt.plural(r.count.toLong(), "прослушивание", "прослушивания", "прослушиваний")

/** Музыка: на телефоне — вкладки, на широком экране — топы и жанры/саундтреки в две колонки. */
@Composable
fun MusicScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val s = dashboard?.stats
    val color = CategoryColors.of(ActivityCategory.MUSIC)
    val ytColor = app.yearbook.ui.theme.SourceColors.YouTube
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val hasYtm = (s?.ytmMs ?: 0) > 0
    val hasPlays = (s?.playCount ?: 0) > 0
    val tabs = listOfNotNull("Артисты", "Треки", "Альбомы", "Плейлисты", "Жанры", if (hasYtm) "Не распознано" else null)
    var musicQuery by rememberSaveable { mutableStateOf("") }
    val musicSorts = remember {
        listOf(
            SortOption<Ranked>("Время", compareByDescending { it.valueMs }),
            SortOption("Прослушивания", compareByDescending { it.count }),
            SortOption("Название", compareBy { it.name.lowercase() }),
        )
    }
    var musicSortLabel by rememberSaveable { mutableStateOf(musicSorts.first().label) }
    val musicSort = musicSorts.first { it.label == musicSortLabel }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        PeriodBar(vm)
        if (s == null || (!hasPlays && !hasYtm)) {
            EmptyHint("Нет прослушиваний за период. Подключите Spotify или YouTube Music в настройках.")
            return@Column
        }
        Text(Fmt.hours(s.musicTotalMs + s.ytmMs), style = NumberStyle)
        Text("${Fmt.plural((s.playCount + s.ytmPlays).toLong(), "прослушивание", "прослушивания", "прослушиваний")} · ${Fmt.plural(s.topArtists.size.toLong(), "артист", "артиста", "артистов")}",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val spotifyMs = s.musicTotalMs + s.ytmMs - s.ytmTotalMs
        if (s.ytmTotalMs > 0 && spotifyMs > 0) SourceSplit(spotifyMs, s.ytmTotalMs)
        FunFactLine(dashboard?.facts, "music")
        val list: (Int) -> List<Ranked> = { i ->
            when (i) { 0 -> s.topArtists; 1 -> s.topTracks; 2 -> s.topAlbums; 3 -> s.topPlaylists; else -> s.musicGenres }
                .sortedWith(musicSort.comparator).take(25)
        }
        ListControls(musicQuery, { musicQuery = it }, musicSorts, musicSort, { musicSortLabel = it.label }, placeholder = "Найти артиста, трек, альбом")
        if (musicQuery.isNotBlank()) {
            MusicSearch(vm, s, musicQuery, musicSort.comparator, color, ytColor)
            return@Column
        }
        if (width == WidthClass.COMPACT || width == WidthClass.MEDIUM) {
            SecondaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                if (tab == 5) YtmLists(vm, s.topYtmTracks, ytColor)
                else {
                    val valueText: (Ranked) -> String = if (tab == 4) ({ r -> Fmt.hours(r.valueMs) }) else ::plays
                    RankList(list(tab), color, onOpen = musicOpener(vm, tab), valueText = valueText)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (hasPlays) SectionCard("Артисты") { RankList(list(0).take(10), color, onOpen = musicOpener(vm, 0), valueText = ::plays) }
                    if (hasPlays) SectionCard("Треки") { RankList(list(1).take(10), color, onOpen = musicOpener(vm, 1), valueText = ::plays) }
                    if (hasYtm) SectionCard("YouTube Music, не распознано · ${Fmt.hours(s.ytmMs)}") { YtmLists(vm, s.topYtmTracks, ytColor, limit = 10) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (s.topAlbums.isNotEmpty()) SectionCard("Альбомы") { RankList(list(2).take(10), color, onOpen = musicOpener(vm, 2), valueText = ::plays) }
                    if (s.musicGenres.isNotEmpty()) SectionCard("Жанры") { RankList(s.musicGenres.take(10), color) }
                    s.soundtracks.forEach { st ->
                        SectionCard("Во время «${st.title}»") { RankList(st.artists, color, onOpen = musicOpener(vm, 0)) }
                    }
                }
            }
        }
    }
}

/**
 * Поиск на вкладке «Музыка»: по всему, что вы слушали за всё время. Плейлисты, жанры и нераспознанное
 * из YouTube Music считаются только за период, поэтому ищутся в нём.
 */
@Composable
private fun MusicSearch(
    vm: AppViewModel, s: app.yearbook.analytics.PeriodStats, query: String, order: Comparator<Ranked>,
    color: androidx.compose.ui.graphics.Color, ytColor: androidx.compose.ui.graphics.Color,
) {
    val version by vm.dataVersion.collectAsState()
    val library by androidx.compose.runtime.produceState<app.yearbook.analytics.MusicLibrary?>(null, version) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { app.yearbook.analytics.MusicLibrary.load(vm.graph.sql) }
    }
    val found = remember(library, query) { library?.search(query) }
    if (found == null) { Loading(); return }
    fun List<app.yearbook.analytics.MusicLibrary.Entry>.ranked() = map { it.item.copy(name = it.title) }
    fun List<Ranked>.inPeriod() = filter { matches(it.name, query) }
    val playlists = s.topPlaylists.inPeriod(); val genres = s.musicGenres.inPeriod(); val unknown = s.topYtmTracks.inPeriod()
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FoundSection("Артисты", "artists", query, found.artists.ranked(), order, color, musicOpener(vm, 0))
        FoundSection("Треки", "tracks", query, found.tracks.ranked(), order, color, musicOpener(vm, 1))
        FoundSection("Альбомы", "albums", query, found.albums.ranked(), order, color, musicOpener(vm, 2))
        FoundSection("Плейлисты за период", "playlists", query, playlists, order, color, null)
        if (genres.isNotEmpty()) SectionCard("Жанры за период") { RankList(genres, color) }
        if (unknown.isNotEmpty()) SectionCard("YouTube Music, не распознано за период") { YtmLists(vm, unknown, ytColor, limit = 100) }
        if (found.artists.isEmpty() && found.tracks.isEmpty() && found.albums.isEmpty() && playlists.isEmpty() && genres.isEmpty() && unknown.isEmpty()) {
            EmptyHint("В вашей музыке ничего не найдено.")
        } else EmptyHint("Артисты, треки и альбомы — за всё время, выбранный период на них не влияет.")
    }
}

/** Раздел найденного: сначала первые строки, остальные — по кнопке. */
@Composable
private fun FoundSection(
    title: String, key: String, query: String, items: List<Ranked>, order: Comparator<Ranked>,
    color: androidx.compose.ui.graphics.Color, onOpen: ((Ranked) -> Unit)?,
) {
    if (items.isEmpty()) return
    var all by remember(key, query) { mutableStateOf(false) }
    val sorted = items.sortedWith(order)
    SectionCard("$title · ${items.size}") {
        RankList(if (all) sorted else sorted.take(10), color, onOpen = onOpen, valueText = ::plays)
        if (!all && items.size > 10) TextButton(onClick = { all = true }) { Text("Показать все") }
    }
}

/** Доля источников в общем времени музыки: полоса Spotify (зелёная) и YouTube Music (красная). */
@Composable
private fun SourceSplit(spotifyMs: Long, ytmMs: Long) {
    val total = (spotifyMs + ytmMs).coerceAtLeast(1)
    Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(8.dp)) {
            if (spotifyMs > 0) androidx.compose.foundation.layout.Box(
                Modifier.weight(spotifyMs.toFloat() / total).fillMaxHeight()
                    .background(app.yearbook.ui.theme.SourceColors.Spotify, androidx.compose.foundation.shape.RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp)),
            )
            if (ytmMs > 0) androidx.compose.foundation.layout.Box(
                Modifier.weight(ytmMs.toFloat() / total).fillMaxHeight()
                    .background(app.yearbook.ui.theme.SourceColors.YouTube, androidx.compose.foundation.shape.RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("● Spotify ${Fmt.hours(spotifyMs)}", color = app.yearbook.ui.theme.SourceColors.Spotify, style = MaterialTheme.typography.bodySmall)
            Text("● YouTube Music ${Fmt.hours(ytmMs)}", color = app.yearbook.ui.theme.SourceColors.YouTube, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Треки YouTube Music, которые не удалось опознать: нажатие — выбрать вручную. Распознанные — в общих списках. */
@Composable
private fun YtmLists(vm: AppViewModel, tracks: List<Ranked>, color: androidx.compose.ui.graphics.Color, limit: Int = 25) {
    RankList(tracks.take(limit), color, onOpen = { vm.nav.open(Entity.YtMatch(it.id.substringBefore('\n'), it.id.substringAfter('\n'))) }) {
        Fmt.plural(it.count.toLong(), "раз", "раза", "раз") + " · " + Fmt.hours(it.valueMs)
    }
    EmptyHint("Нажмите на трек, чтобы выбрать его вручную. Остальное из YouTube Music уже в общих списках вместе со Spotify.")
}

@Composable
fun AnimeScreen(vm: AppViewModel, width: WidthClass) = MalScreen(vm, width, MediaKind.ANIME)

@Composable
fun MangaScreen(vm: AppViewModel, width: WidthClass) = MalScreen(vm, width, MediaKind.MANGA)

/** Телефон: аниме и манга — один пункт нижней панели с вкладками (иначе панель не помещается). */
@Composable
fun MediaScreen(vm: AppViewModel, width: WidthClass) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SecondaryTabRow(selectedTabIndex = tab) {
            listOf("Музыка", "Аниме", "Манга", "Кино").forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
        }
        when (tab) {
            0 -> MusicScreen(vm, width)
            1 -> MalScreen(vm, width, MediaKind.ANIME)
            2 -> MalScreen(vm, width, MediaKind.MANGA)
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
            val genreCard = @Composable { m: Modifier -> SectionCard("Жанры", m) { RankList(genres.take(10), color) } }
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

/** Вкладки музыки: 0 — артисты, 1 — треки, 2 — альбомы; плейлисты и жанры страниц не имеют. */
internal fun musicOpener(vm: AppViewModel, tab: Int): ((Ranked) -> Unit)? = when (tab) {
    0 -> { r -> vm.nav.open(Entity.Artist(r.id)) }
    1 -> { r -> vm.nav.open(Entity.Track(r.id)) }
    2 -> { r -> vm.nav.open(Entity.Album(r.id)) }
    else -> null
}
