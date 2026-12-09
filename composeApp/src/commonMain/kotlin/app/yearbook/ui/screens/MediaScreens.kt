package app.yearbook.ui.screens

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
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Артисты", "Треки", "Альбомы", "Плейлисты", "Жанры")
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        PeriodBar(vm)
        if (s == null || s.playCount == 0) {
            EmptyHint("Нет прослушиваний за период. Подключите Spotify в настройках.")
            return@Column
        }
        Text(Fmt.hours(s.musicTotalMs), style = NumberStyle)
        Text("${Fmt.plural(s.playCount.toLong(), "прослушивание", "прослушивания", "прослушиваний")} · ${Fmt.plural(s.topArtists.size.toLong(), "артист", "артиста", "артистов")}",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val list: (Int) -> List<Ranked> = { i ->
            when (i) { 0 -> s.topArtists; 1 -> s.topTracks; 2 -> s.topAlbums; 3 -> s.topPlaylists; else -> s.musicGenres }.take(25)
        }
        if (width == WidthClass.COMPACT || width == WidthClass.MEDIUM) {
            SecondaryScrollableTabRow(selectedTabIndex = tab, edgePadding = 0.dp) {
                tabs.forEachIndexed { i, t -> Tab(selected = tab == i, onClick = { tab = i }, text = { Text(t) }) }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 12.dp)) {
                val valueText: (Ranked) -> String = if (tab == 4) ({ r -> Fmt.hours(r.valueMs) }) else ::plays
                RankList(list(tab), color, valueText = valueText)
            }
        } else {
            Row(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionCard("Артисты") { RankList(list(0).take(10), color, valueText = ::plays) }
                    SectionCard("Треки") { RankList(list(1).take(10), color, valueText = ::plays) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionCard("Альбомы") { RankList(list(2).take(10), color, valueText = ::plays) }
                    if (s.musicGenres.isNotEmpty()) SectionCard("Жанры") { RankList(s.musicGenres.take(10), color) }
                    s.soundtracks.forEach { st ->
                        SectionCard("Во время «${st.title}»") { RankList(st.artists, color) }
                    }
                }
            }
        }
    }
}

@Composable
fun AnimeScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val s = dashboard?.stats
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PeriodBar(vm)
        if (s == null || (s.animeEpisodes == 0 && s.mangaChapters == 0)) {
            EmptyHint("Нет прогресса за период. Подключите MyAnimeList в настройках.")
            return@Column
        }
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column {
                Text(Fmt.grouped(s.animeEpisodes.toLong()), style = NumberStyle)
                Text("серий · ≈${Fmt.hours(s.animeEstimatedMs)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Column {
                Text(Fmt.grouped(s.mangaChapters.toLong()), style = NumberStyle)
                Text("глав манги · оценка ≈${Fmt.hours(s.mangaEstimatedMs)}", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (width == WidthClass.COMPACT) {
            if (s.topAnime.isNotEmpty()) AnimeTop(s.topAnime, Modifier.fillMaxWidth())
            if (s.topManga.isNotEmpty()) MangaTop(s.topManga, Modifier.fillMaxWidth())
            if (s.animeGenres.isNotEmpty()) AnimeGenres(s.animeGenres, Modifier.fillMaxWidth())
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (s.topAnime.isNotEmpty()) AnimeTop(s.topAnime, Modifier.weight(1f))
                if (s.topManga.isNotEmpty()) MangaTop(s.topManga, Modifier.weight(1f))
            }
            if (s.animeGenres.isNotEmpty()) AnimeGenres(s.animeGenres, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun AnimeTop(items: List<Ranked>, modifier: Modifier) = SectionCard("Аниме", modifier) {
    RankList(items.take(10), CategoryColors.of(ActivityCategory.ANIME)) { Fmt.plural(it.count.toLong(), "серия", "серии", "серий") }
}

@Composable
private fun MangaTop(items: List<Ranked>, modifier: Modifier) = SectionCard("Манга", modifier) {
    RankList(items.take(10), CategoryColors.of(ActivityCategory.MANGA)) { Fmt.plural(it.count.toLong(), "глава", "главы", "глав") }
}

@Composable
private fun AnimeGenres(items: List<Ranked>, modifier: Modifier) = SectionCard("Жанры", modifier) {
    RankList(items.take(10), CategoryColors.of(ActivityCategory.ANIME))
}
