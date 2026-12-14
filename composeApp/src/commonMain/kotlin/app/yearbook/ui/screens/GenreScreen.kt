package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.ActivityFilter
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.Ranked
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.GenreDomain
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.FilterChips
import app.yearbook.ui.FilterRow
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.PeriodChoice
import app.yearbook.ui.SectionCard
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.AreaChart
import app.yearbook.ui.charts.BarSegment
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.charts.StackedBar
import app.yearbook.ui.charts.StackedBarChart
import app.yearbook.ui.gameSources
import app.yearbook.ui.musicSources
import app.yearbook.ui.rememberNarrowed
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle

internal fun categoryOf(d: GenreDomain) = when (d) {
    GenreDomain.GAME -> ActivityCategory.GAMES
    GenreDomain.MUSIC -> ActivityCategory.MUSIC
    GenreDomain.ANIME -> ActivityCategory.ANIME
    GenreDomain.MANGA -> ActivityCategory.MANGA
}

private fun genresOf(d: GenreDomain, s: PeriodStats) = when (d) {
    GenreDomain.GAME -> s.gameGenres
    GenreDomain.MUSIC -> s.musicGenres
    GenreDomain.ANIME -> s.animeGenres
    GenreDomain.MANGA -> s.mangaGenres
}

/** Открыть жанр из списка [Ranked], где имя — название жанра. */
internal fun genreOpener(vm: AppViewModel, domain: GenreDomain): (Ranked) -> Unit = { vm.nav.open(Entity.Genre(domain, it.name)) }

/** Жанр: сколько времени за период, как менялось, что в нём и какие жанры рядом. */
@Composable
internal fun GenreScreen(vm: AppViewModel, e: Entity.Genre, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    var source by rememberSaveable { mutableStateOf<String?>(null) }
    val narrowed by rememberNarrowed(vm, ActivityFilter(e.domain, e.name, source))
    val color = CategoryColors.of(categoryOf(e.domain))
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodBar(vm)
        val sources = when (e.domain) {
            GenreDomain.MUSIC -> musicSources(dashboard?.data)
            GenreDomain.GAME -> gameSources(dashboard?.data)
            else -> emptyList()
        }
        FilterRow { FilterChips(sources, source) { source = it } }
        val d = dashboard
        val s = narrowed?.stats
        if (d == null || s == null) { Loading(); return@Column }
        val total = when (e.domain) {
            GenreDomain.GAME -> s.gamesTotalMs
            GenreDomain.MUSIC -> s.musicTotalMs
            GenreDomain.ANIME -> s.animeEstimatedMs
            GenreDomain.MANGA -> s.mangaEstimatedMs
        }
        if (total == 0L) {
            EmptyHint("За этот период в жанре «${e.name}» ничего нет. Выберите другой месяц или год.")
            return@Column
        }
        val whole = when (e.domain) {
            GenreDomain.GAME -> d.stats.gamesTotalMs
            GenreDomain.MUSIC -> d.stats.musicTotalMs
            GenreDomain.ANIME -> d.stats.animeEstimatedMs
            GenreDomain.MANGA -> d.stats.mangaEstimatedMs
        }
        Column {
            Text(Fmt.hours(total), style = NumberStyle)
            Text(
                "${Fmt.percent(total, whole)} " + when (e.domain) {
                    GenreDomain.GAME -> "игрового времени · ${Fmt.plural(s.topGames.size.toLong(), "игра", "игры", "игр")}"
                    GenreDomain.MUSIC -> "времени с музыкой · ${Fmt.plural(s.playCount.toLong(), "прослушивание", "прослушивания", "прослушиваний")}"
                    GenreDomain.ANIME -> "времени с аниме · ${Fmt.plural(s.animeEpisodes.toLong(), "серия", "серии", "серий")}"
                    GenreDomain.MANGA -> "времени с мангой · ${Fmt.plural(s.mangaChapters.toLong(), "глава", "главы", "глав")}"
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val lists: List<@Composable (Modifier) -> Unit> = buildList {
            when (e.domain) {
                GenreDomain.GAME -> add { m -> Top("Игры", s.topGames, color, m, { vm.nav.open(Entity.Game(it.id)) }) }
                GenreDomain.MUSIC -> {
                    add { m -> Top("Артисты", s.topArtists, color, m, { vm.nav.open(Entity.Artist(it.id)) }) }
                    add { m -> Top("Треки", s.topTracks, color, m, { vm.nav.open(Entity.Track(it.id)) }) }
                    if (s.topAlbums.isNotEmpty()) add { m -> Top("Альбомы", s.topAlbums, color, m, { vm.nav.open(Entity.Album(it.id)) }) }
                }
                GenreDomain.ANIME -> add { m -> Top("Аниме", s.topAnime, color, m, { vm.nav.open(Entity.MalMedia(it.id)) }) }
                GenreDomain.MANGA -> add { m -> Top("Манга", s.topManga, color, m, { vm.nav.open(Entity.MalMedia(it.id)) }) }
            }
            add { m ->
                SectionCard("Когда", m) {
                    when (val c = d.choice) {
                        is PeriodChoice.Year -> StackedBarChart(
                            (1..12).map { n ->
                                val key = c.year * 100 + n
                                StackedBar(Fmt.monthsShort[n - 1], listOf(BarSegment(color, (s.byMonth[key]?.values?.sum() ?: 0L).toFloat())), title = Fmt.monthKey(key))
                            },
                            format = { Fmt.hours(it.toLong()) },
                        )
                        is PeriodChoice.Month -> {
                            val from = c.period.startDate.epochDay
                            AreaChart((from until c.period.endDateExclusive.epochDay).map { (s.byDay[it] ?: 0L) / 3_600_000f }, color, pointLabel = { i ->
                                "${Fmt.date(Calendar.fromEpochDay(from + i))} · ${Fmt.hours(s.byDay[from + i] ?: 0L)}"
                            })
                        }
                    }
                }
            }
            val near = genresOf(e.domain, s).filter { !it.name.equals(e.name, ignoreCase = true) }.take(12)
            if (near.isNotEmpty()) add { m ->
                SectionCard("Встречаются вместе", m) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        near.forEach { g -> AssistChip(onClick = { vm.nav.open(Entity.Genre(e.domain, g.name)) }, label = { Text(g.name) }) }
                    }
                }
            }
        }
        val columns = if (width == WidthClass.COMPACT || width == WidthClass.MEDIUM) 1 else 2
        Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            repeat(columns) { c ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    lists.filterIndexed { i, _ -> i % columns == c }.forEach { it(Modifier.fillMaxWidth()) }
                }
            }
        }
    }
}

@Composable
private fun Top(title: String, items: List<Ranked>, color: androidx.compose.ui.graphics.Color, modifier: Modifier, onOpen: (Ranked) -> Unit) {
    var limit by remember(title, items) { mutableIntStateOf(10) }
    SectionCard("$title · ${items.size}", modifier) {
        RankList(items.take(limit), color, onOpen = onOpen)
        if (items.size > limit) TextButton(onClick = { limit += 20 }) { Text("Показать ещё") }
    }
}
