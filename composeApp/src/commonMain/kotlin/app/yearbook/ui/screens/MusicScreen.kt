package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.ActivityData
import app.yearbook.analytics.ActivityFilter
import app.yearbook.analytics.MusicLibrary
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.Ranked
import app.yearbook.analytics.TimeSplit
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.GenreDomain
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.FilterChips
import app.yearbook.ui.FilterMenu
import app.yearbook.ui.FilterOption
import app.yearbook.ui.FilterRow
import app.yearbook.ui.Fmt
import app.yearbook.ui.ListControls
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.SortOption
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.matches
import app.yearbook.ui.musicSources
import app.yearbook.ui.rememberNarrowed
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle
import app.yearbook.ui.theme.SourceColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun plays(r: Ranked) = Fmt.plural(r.count.toLong(), "прослушивание", "прослушивания", "прослушиваний")

/** Что показывает топ. */
private enum class MusicTop(val title: String) { ARTISTS("Артисты"), TRACKS("Треки"), ALBUMS("Альбомы"), PLAYLISTS("Плейлисты") }

private val musicSorts = listOf(
    SortOption<Ranked>("Время", compareByDescending { it.valueMs }),
    SortOption("Прослушивания", compareByDescending { it.count }),
    SortOption("Название", compareBy { it.name.lowercase() }),
)

/** Музыка: сводка, фильтры, один топ с переключателем и рядом — недавнее, жанры, музыка во время игр. */
@Composable
fun MusicScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val color = CategoryColors.of(ActivityCategory.MUSIC)
    var query by rememberSaveable { mutableStateOf("") }
    var genre by rememberSaveable { mutableStateOf<String?>(null) }
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    var sortLabel by rememberSaveable { mutableStateOf(musicSorts.first().label) }
    val sort = musicSorts.first { it.label == sortLabel }
    val filter = ActivityFilter(GenreDomain.MUSIC, genre, source)
    val narrowed by rememberNarrowed(vm, filter)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodBar(vm)
        val all = dashboard?.stats
        if (all == null) { Loading(); return@Column }
        if (all.playCount == 0 && all.ytmPlays == 0) {
            EmptyHint("Нет прослушиваний за период. Подключите Spotify или YouTube Music в настройках.")
            return@Column
        }
        ListControls(query, { query = it }, musicSorts, sort, { sortLabel = it.label }, placeholder = "Найти артиста, трек, альбом")
        if (query.isNotBlank()) {
            MusicSearch(vm, all, query, sort.comparator, color)
            return@Column
        }
        FilterRow {
            FilterChips(musicSources(dashboard?.data), source) { source = it }
            FilterMenu("Жанр", all.musicGenres.map { FilterOption(it.name, it.name) }, genre) { genre = it }
        }
        val n = narrowed ?: return@Column Loading()
        val s = n.stats
        Summary(s, all, filter)
        if (filter.isEmpty) FunFactLine(dashboard?.facts, "music")
        if (s.playCount == 0 && s.ytmPlays == 0) { EmptyHint("Под этот фильтр ничего не подошло."); return@Column }

        val top = @Composable { MusicTopCard(vm, s, sort.comparator, color) }
        val side: @Composable ColumnScope.() -> Unit = {
            RecentCard(vm, n.data)
            if (s.musicGenres.isNotEmpty()) GenresCard(s, color) { vm.nav.open(Entity.Genre(GenreDomain.MUSIC, it.name)) }
            // Музыка во время игр — про пересечение двух разделов, под музыкальный фильтр она не пересчитывается.
            if (filter.isEmpty && s.soundtracks.isNotEmpty()) SoundtracksCard(vm, s, color)
            if (s.topYtmTracks.isNotEmpty()) SectionCard("YouTube Music, не распознано · ${Fmt.hours(s.ytmMs)}") { Unrecognised(vm, s.topYtmTracks, limit = 5) }
        }
        if (width == WidthClass.COMPACT || width == WidthClass.MEDIUM) { top(); side() }
        else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1.25f)) { top() }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp), content = side)
        }
    }
}

/** Итог: время, прослушивания, сколько было фоном и доля источников. */
@Composable
private fun Summary(s: PeriodStats, all: PeriodStats, filter: ActivityFilter) {
    val time = s.musicTotalMs + s.ytmMs
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(Fmt.hours(time), style = NumberStyle)
        Text(
            "${Fmt.plural((s.playCount + s.ytmPlays).toLong(), "прослушивание", "прослушивания", "прослушиваний")} · " +
                "${Fmt.plural(s.topArtists.size.toLong(), "артист", "артиста", "артистов")} · ${Fmt.plural(s.topTracks.size.toLong(), "трек", "трека", "треков")}" +
                if (filter.isEmpty) "" else " · ${Fmt.percent(time, all.musicTotalMs + all.ytmMs)} всей музыки",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (filter.isEmpty) {
            val background = s.byState.filterKeys { it.withMusic }.toList().sortedWith(compareBy(TimeSplit.order) { it.first })
            if (background.isNotEmpty()) Text(
                "Фоном — " + background.joinToString(" · ") { (st, ms) -> "${Fmt.category(st.main)} ${Fmt.hours(ms)}" },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val spotify = time - s.ytmTotalMs
        if (s.ytmTotalMs > 0 && spotify > 0) SourceSplit(spotify, s.ytmTotalMs)
    }
}

/** Один топ вместо нескольких карточек: что показать, выбирают чипы. Список растёт по кнопке. */
@Composable
private fun MusicTopCard(vm: AppViewModel, s: PeriodStats, order: Comparator<Ranked>, color: Color) {
    var kind by rememberSaveable { mutableStateOf(MusicTop.ARTISTS) }
    fun list(k: MusicTop) = when (k) {
        MusicTop.ARTISTS -> s.topArtists
        MusicTop.TRACKS -> s.topTracks
        MusicTop.ALBUMS -> s.topAlbums
        MusicTop.PLAYLISTS -> s.topPlaylists
    }
    val shown = if (list(kind).isEmpty()) MusicTop.entries.firstOrNull { list(it).isNotEmpty() } ?: return else kind
    val items = remember(s, shown, order) { list(shown).sortedWith(order) }
    var limit by remember(s, shown, order) { mutableIntStateOf(10) }
    SectionCard("Топ") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MusicTop.entries.filter { list(it).isNotEmpty() }.forEach { k ->
                FilterChip(selected = k == shown, onClick = { kind = k }, label = { Text("${k.title} · ${list(k).size}") })
            }
        }
        val max = items.maxOfOrNull { it.valueMs } ?: 1
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            items.take(limit).forEachIndexed { i, r ->
                val open: (() -> Unit)? = when (shown) {
                    MusicTop.ARTISTS -> ({ vm.nav.open(Entity.Artist(r.id)) })
                    MusicTop.TRACKS -> ({ vm.nav.open(Entity.Track(r.id)) })
                    MusicTop.ALBUMS -> ({ vm.nav.open(Entity.Album(r.id)) })
                    MusicTop.PLAYLISTS -> null
                }
                CoverRow(
                    vm, r.name.substringBeforeLast(" — ").takeIf { shown == MusicTop.TRACKS } ?: r.name,
                    r.name.substringAfterLast(" — ", "").takeIf { shown == MusicTop.TRACKS && it.isNotEmpty() },
                    r.imageUrl, rank = i + 1, value = Fmt.hours(r.valueMs), note = Fmt.plural(r.count.toLong(), "раз", "раза", "раз"),
                    shape = if (shown == MusicTop.ARTISTS) CircleShape else RoundedCornerShape(6.dp), cover = shown != MusicTop.PLAYLISTS,
                    share = r.valueMs.toFloat() / max, color = color, onClick = open,
                )
            }
        }
        if (items.size > limit) TextButton(onClick = { limit += 20 }) { Text("Показать ещё") }
    }
}

/** Строка с обложкой: место, название, подпись, значение и тонкая полоса доли. */
@Composable
private fun CoverRow(
    vm: AppViewModel, title: String, subtitle: String?, image: String?, value: String, note: String? = null, rank: Int? = null,
    shape: Shape = RoundedCornerShape(6.dp), cover: Boolean = true, share: Float? = null, color: Color = Color.Unspecified, onClick: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        rank?.let { Text("$it", Modifier.width(24.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (cover) RemoteImage(vm, image, null, Modifier.size(42.dp), shape)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            share?.let {
                Box(Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    Box(Modifier.fillMaxWidth(it.coerceIn(0f, 1f)).fillMaxHeight().background(color))
                }
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(value, style = MaterialTheme.typography.labelLarge)
            note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

/** Последние прослушивания периода. Повторы одного трека подряд сложены в одну строку. */
@Composable
private fun RecentCard(vm: AppViewModel, data: ActivityData) {
    var limit by remember(data) { mutableIntStateOf(6) }
    val recent = remember(data) {
        val groups = ArrayList<Pair<app.yearbook.analytics.PlayRow, Int>>()
        for (p in data.plays.sortedByDescending { it.interval.start }) {
            if (groups.lastOrNull()?.first?.trackId == p.trackId) groups[groups.size - 1] = groups.last().let { it.first to it.second + 1 }
            else if (groups.size < RECENT_MAX) groups += p to 1 else break
        }
        groups
    }
    if (recent.isEmpty()) return
    SectionCard("Недавнее") {
        Column {
            recent.take(limit).forEach { (p, n) ->
                CoverRow(
                    vm, p.trackName, data.trackArtists[p.trackId]?.joinToString(", ") { it.artistName }, p.albumImage,
                    value = whenPlayed(vm, p.interval.start, p.interval.offsetMin), note = if (n > 1) Fmt.plural(n.toLong(), "раз", "раза", "раз") + " подряд" else null,
                    onClick = { vm.nav.open(Entity.Track(p.trackId)) },
                )
            }
        }
        if (recent.size > limit) TextButton(onClick = { limit += 20 }) { Text("Показать ещё") }
    }
}

private const val RECENT_MAX = 100

/** Сегодня — время, раньше — день. */
private fun whenPlayed(vm: AppViewModel, at: Long, offset: Int): String {
    val now = vm.graph.clock.nowMs()
    val day = Calendar.localDate(at, offset)
    val today = Calendar.localDate(now, vm.graph.clock.utcOffsetMinutes(now))
    val minutes = (Calendar.localMs(at, offset) / 60_000).mod(24 * 60)
    val time = "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}"
    return when (today.epochDay - day.epochDay) {
        0L -> time
        1L -> "вчера, $time"
        else -> "${day.day} ${Fmt.monthsShort[day.month - 1]}, $time"
    }
}

@Composable
private fun GenresCard(s: PeriodStats, color: Color, onOpen: (Ranked) -> Unit) {
    var limit by remember(s) { mutableIntStateOf(8) }
    SectionCard("Жанры") {
        RankList(s.musicGenres.take(limit), color, onOpen = onOpen)
        if (s.musicGenres.size > limit) TextButton(onClick = { limit += 20 }) { Text("Показать ещё") }
    }
}

/** Что звучало во время игр: одна карточка с выбором игры вместо карточки на каждую. */
@Composable
private fun SoundtracksCard(vm: AppViewModel, s: PeriodStats, color: Color) {
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val st = s.soundtracks.firstOrNull { it.gameId == chosen } ?: s.soundtracks.first()
    SectionCard("Во время игр") {
        if (s.soundtracks.size > 1) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            s.soundtracks.forEach { g -> FilterChip(selected = g.gameId == st.gameId, onClick = { chosen = g.gameId }, label = { Text(g.title, maxLines = 1) }) }
        }
        Text("${st.title}: музыка звучала ${Fmt.hours(st.overlapMs)}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RankList(st.artists, color, onOpen = { vm.nav.open(Entity.Artist(it.id)) })
    }
}

/**
 * Поиск: по всему, что вы слушали за всё время. Плейлисты, жанры и нераспознанное из YouTube Music
 * считаются только за период, поэтому ищутся в нём.
 */
@Composable
private fun MusicSearch(vm: AppViewModel, s: PeriodStats, query: String, order: Comparator<Ranked>, color: Color) {
    val version by vm.dataVersion.collectAsState()
    val library by produceState<MusicLibrary?>(null, version) { value = withContext(Dispatchers.Default) { MusicLibrary.load(vm.graph.sql) } }
    val found = remember(library, query) { library?.search(query) }
    if (found == null) { Loading(); return }
    fun List<MusicLibrary.Entry>.ranked() = map { it.item.copy(name = it.title) }
    fun List<Ranked>.inPeriod() = filter { matches(it.name, query) }
    val playlists = s.topPlaylists.inPeriod()
    val genres = s.musicGenres.inPeriod()
    val unknown = s.topYtmTracks.inPeriod()
    FoundSection("Артисты", "artists", query, found.artists.ranked(), order, color) { vm.nav.open(Entity.Artist(it.id)) }
    FoundSection("Треки", "tracks", query, found.tracks.ranked(), order, color) { vm.nav.open(Entity.Track(it.id)) }
    FoundSection("Альбомы", "albums", query, found.albums.ranked(), order, color) { vm.nav.open(Entity.Album(it.id)) }
    FoundSection("Плейлисты за период", "playlists", query, playlists, order, color, null)
    if (genres.isNotEmpty()) SectionCard("Жанры за период") { RankList(genres, color, onOpen = { vm.nav.open(Entity.Genre(GenreDomain.MUSIC, it.name)) }) }
    if (unknown.isNotEmpty()) SectionCard("YouTube Music, не распознано за период") { Unrecognised(vm, unknown, limit = 100) }
    if (found.artists.isEmpty() && found.tracks.isEmpty() && found.albums.isEmpty() && playlists.isEmpty() && genres.isEmpty() && unknown.isEmpty()) {
        EmptyHint("В вашей музыке ничего не найдено.")
    } else EmptyHint("Артисты, треки и альбомы — за всё время, выбранный период на них не влияет.")
}

/** Раздел найденного: сначала первые строки, остальные — по кнопке. */
@Composable
private fun FoundSection(title: String, key: String, query: String, items: List<Ranked>, order: Comparator<Ranked>, color: Color, onOpen: ((Ranked) -> Unit)?) {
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
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
            Box(Modifier.weight(spotifyMs.toFloat() / total).fillMaxHeight().background(SourceColors.Spotify))
            Box(Modifier.weight(ytmMs.toFloat() / total).fillMaxHeight().background(SourceColors.YouTube))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("● Spotify ${Fmt.hours(spotifyMs)}", color = SourceColors.Spotify, style = MaterialTheme.typography.bodySmall)
            Text("● YouTube Music ${Fmt.hours(ytmMs)}", color = SourceColors.YouTube, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Треки YouTube Music, которые не удалось опознать: нажатие — выбрать вручную. Распознанные — в общих списках. */
@Composable
private fun Unrecognised(vm: AppViewModel, tracks: List<Ranked>, limit: Int) {
    var shown by remember(tracks) { mutableIntStateOf(limit) }
    RankList(tracks.take(shown), SourceColors.YouTube, onOpen = { vm.nav.open(Entity.YtMatch(it.id.substringBefore('\n'), it.id.substringAfter('\n'))) }) {
        Fmt.plural(it.count.toLong(), "раз", "раза", "раз") + " · " + Fmt.hours(it.valueMs)
    }
    if (tracks.size > shown) TextButton(onClick = { shown += 20 }) { Text("Показать ещё") }
    EmptyHint("Нажмите на трек, чтобы выбрать его вручную. Остальное из YouTube Music уже в общих списках вместе со Spotify.")
}
