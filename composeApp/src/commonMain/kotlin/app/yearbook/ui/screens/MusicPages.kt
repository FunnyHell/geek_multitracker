package app.yearbook.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.collector.music.AlbumInfo
import app.yearbook.collector.music.ArtistInfo
import app.yearbook.collector.music.Lyrics
import app.yearbook.collector.music.TrackInfo
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Collab
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.LocalAlbum
import app.yearbook.ui.LocalArtist
import app.yearbook.ui.LocalTrack
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import app.yearbook.ui.artistIdByName
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.listenLinks
import app.yearbook.ui.localAlbum
import app.yearbook.ui.localArtist
import app.yearbook.ui.localTrack
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.youtubeSearch
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private fun AppViewModel.day(ms: Long?): String? = ms?.let { Fmt.date(Calendar.localDate(it, graph.clock.utcOffsetMinutes(it))) }

private fun minSec(sec: Int) = "${sec / 60}:${(sec % 60).toString().padStart(2, '0')}"

/** Обложка слева, сведения справа на широком экране; друг под другом на телефоне. */
@Composable
private fun HeroLayout(vm: AppViewModel, width: WidthClass, image: String?, title: String, round: Boolean = false, info: @Composable () -> Unit) {
    val shape = if (round) CircleShape else RoundedCornerShape(12.dp)
    if (width == WidthClass.COMPACT) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            RemoteImage(vm, image, title, Modifier.fillMaxWidth(0.6f).aspectRatio(1f).align(Alignment.CenterHorizontally), shape)
            info()
        }
    } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        RemoteImage(vm, image, title, Modifier.width(220.dp).aspectRatio(1f), shape)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { info() }
    }
}

@Composable
private fun ArtistLinks(vm: AppViewModel, artists: List<Pair<String, String>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        artists.forEachIndexed { i, (id, name) ->
            Text(
                name + if (i < artists.lastIndex) "," else "", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary, modifier = Modifier.clickable { vm.nav.open(Entity.Artist(id)) },
            )
        }
    }
}

@Composable
private fun ListenButtons(vm: AppViewModel, links: List<Pair<String, String>>, clip: String?) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        links.forEach { (name, url) -> OutlinedButton(onClick = { vm.platform.openUrl(url) }) { Text("$name ↗") } }
        clip?.let { OutlinedButton(onClick = { vm.platform.openUrl(it) }) { Text("Клип на YouTube ↗") } }
    }
}

// ---------------------------------------------------------------- Трек

@Composable
fun TrackPage(vm: AppViewModel, id: String, width: WidthClass) {
    var local by remember(id) { mutableStateOf<LocalTrack?>(null) }
    var info by remember(id) { mutableStateOf<TrackInfo?>(null) }
    var lyrics by remember(id) { mutableStateOf<Lyrics?>(null) }
    var loaded by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        val t = vm.localTrack(id) ?: return@LaunchedEffect
        local = t
        val artist = t.artists.firstOrNull()?.second.orEmpty()
        info = runCatching { vm.graph.music.track(artist, t.name) }.getOrNull()
        lyrics = runCatching { vm.graph.music.lyrics(artist, t.name, t.albumName, (t.durationMs / 1000).toInt()) }.getOrNull()
        loaded = true
    }
    EntityScaffold(vm, "Трек") {
        val t = local ?: return@EntityScaffold Loading()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HeroLayout(vm, width, info?.coverUrl ?: t.albumImage, t.name) {
                Text(t.name, style = MaterialTheme.typography.headlineMedium)
                ArtistLinks(vm, t.artists)
                val i = info
                Facts(
                    listOfNotNull(
                        (t.albumName ?: i?.album)?.let { (i?.albumType ?: albumTypeName(t.albumType)) to it },
                        (i?.releaseDate ?: t.releaseDate)?.let { "Выход" to it },
                        "Длительность" to minSec((t.durationMs / 1000).toInt()),
                        i?.genres?.takeIf { it.isNotEmpty() }?.let { "Жанр" to it.joinToString(", ") },
                        i?.bpm?.let { "Темп" to "${it.toInt()} BPM" },
                        i?.label?.let { "Лейбл" to it },
                        i?.contributors?.takeIf { it.size > t.artists.size }?.let { "Участвуют" to it.joinToString(", ") },
                        ("Ненормативная лексика" to "да").takeIf { t.explicit || i?.explicit == true },
                    ),
                )
                t.albumId?.let { aid -> TextButton(onClick = { vm.nav.open(Entity.Album(aid)) }) { Text("Открыть альбом →") } }
            }
            val query = "${t.artists.firstOrNull()?.second.orEmpty()} ${t.name}"
            ListenButtons(vm, listenLinks(query, "https://open.spotify.com/track/${t.spotifyId}", info?.deezerUrl), youtubeSearch("$query official video"))
            SectionCard("Мои прослушивания") {
                Facts(
                    listOfNotNull(
                        "Прослушиваний" to Fmt.grouped(t.plays.toLong()),
                        "Время" to Fmt.hours(t.totalMs),
                        vm.day(t.firstPlayed)?.let { "Впервые" to it },
                        vm.day(t.lastPlayed)?.let { "Последний раз" to it },
                    ),
                )
            }
            LyricsCard(vm, "${t.artists.firstOrNull()?.second}|${t.name}", lyrics, loaded)
        }
    }
}

private fun albumTypeName(t: String?) = when (t) { "single" -> "Сингл"; "compilation" -> "Сборник"; else -> "Альбом" }

@Composable
private fun LyricsCard(vm: AppViewModel, key: String, lyrics: Lyrics?, loaded: Boolean) {
    val scope = rememberCoroutineScope()
    var translated by remember(key) { mutableStateOf<String?>(null) }
    var showTranslation by remember(key) { mutableStateOf(false) }
    var error by remember(key) { mutableStateOf<String?>(null) }
    SectionCard("Текст") {
        when {
            !loaded -> Loading()
            lyrics == null -> EmptyHint("Текст не найден в LRCLIB.")
            lyrics.instrumental -> EmptyHint("Инструментальная композиция.")
            else -> {
                val text = lyrics.plain ?: lyrics.timed.joinToString("\n") { it.second }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!showTranslation, { showTranslation = false }, label = { Text("Оригинал") })
                    FilterChip(showTranslation, {
                        showTranslation = true
                        if (translated == null) scope.launch {
                            runCatching { vm.graph.music.translate(key, text) }.onSuccess { translated = it }.onFailure { error = it.message }
                        }
                    }, label = { Text("Перевод") })
                    TextButton(onClick = {
                        vm.platform.openUrl("https://translate.google.com/?sl=auto&tl=ru&op=translate&text=" + text.take(4500).encodeToByteArray().joinToString("") { b ->
                            val c = b.toInt().toChar(); if (c.isLetterOrDigit() && b >= 0) c.toString() else "%" + (b.toInt() and 0xFF).toString(16).padStart(2, '0')
                        })
                    }) { Text("В переводчике ↗") }
                }
                error?.let { StatusMessage("Ошибка: $it") }
                val tr = translated
                SelectionContainer {
                    if (showTranslation && tr != null) {
                        // Построчно рядом с оригиналом, если число строк совпало.
                        val a = text.lines(); val b = tr.lines()
                        if (a.size == b.size) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            a.indices.forEach { i ->
                                if (a[i].isBlank()) Spacer(Modifier.height(8.dp)) else Column {
                                    Text(a[i], style = MaterialTheme.typography.bodyMedium)
                                    Text(b[i], style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        } else Text(tr, style = MaterialTheme.typography.bodyMedium)
                    } else if (showTranslation) Text("Перевожу…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else Text(text, style = MaterialTheme.typography.bodyMedium)
                }
                EmptyHint("Текст: LRCLIB. Перевод: Google Translate.")
            }
        }
    }
}

// ---------------------------------------------------------------- Исполнитель

@Composable
fun ArtistPage(vm: AppViewModel, id: String, width: WidthClass) {
    var local by remember(id) { mutableStateOf<LocalArtist?>(null) }
    var info by remember(id) { mutableStateOf<ArtistInfo?>(null) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        val a = vm.localArtist(id) ?: return@LaunchedEffect
        local = a
        runCatching { vm.graph.music.artist(a.name) }.onSuccess { info = it }.onFailure { error = it.message }
    }
    val color = CategoryColors.of(ActivityCategory.MUSIC)
    EntityScaffold(vm, "Исполнитель") {
        val a = local ?: return@EntityScaffold Loading()
        val i = info
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HeroLayout(vm, width, i?.imageUrl ?: a.imageUrl, a.name, round = true) {
                Text(a.name, style = MaterialTheme.typography.headlineMedium)
                i?.disambiguation?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Facts(
                    listOfNotNull(
                        i?.isGroup?.let { "Тип" to if (it) "Группа" else "Исполнитель" },
                        i?.beginYear?.let { "Годы активности" to "$it — ${i.endYear ?: "наст. время"}" },
                        i?.area?.let { "Откуда" to it },
                        i?.fans?.takeIf { it > 0 }?.let { "Поклонников в Deezer" to Fmt.grouped(it) },
                        i?.albums?.takeIf { it.isNotEmpty() }?.let { al ->
                            "Релизы" to al.groupBy { it.type }.entries.joinToString(" · ") { (t, l) -> "$t: ${l.size}" }
                        },
                    ),
                )
                val genres = (i?.genres?.map { it.first } ?: emptyList()).ifEmpty { a.genres }
                if (genres.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { genres.forEach { AssistChip(onClick = {}, label = { Text(it) }) } }
            }
            ListenButtons(vm, listenLinks(a.name, "https://open.spotify.com/artist/${a.spotifyId}", i?.deezerUrl), youtubeSearch("${a.name} official music video"))
            if (i == null && error == null) Loading()
            error?.let { EmptyHint("Каталоги недоступны: $it") }
            i?.summary?.let { s ->
                SectionCard(if (i.isGroup == true) "О группе" else "Об исполнителе") {
                    Text(s, style = MaterialTheme.typography.bodyMedium)
                    i.wikiUrl?.let { TextButton(onClick = { vm.platform.openUrl(it) }) { Text("Википедия ↗") } }
                }
            }
            if (i != null && (i.members.isNotEmpty() || i.memberOf.isNotEmpty())) SectionCard("Состав") {
                i.members.forEach { m ->
                    val localId = remember(m.name) { vm.artistIdByName(m.name) }
                    Row(Modifier.fillMaxWidth().then(if (localId != null) Modifier.clickable { vm.nav.open(Entity.Artist(localId)) } else Modifier)) {
                        Text(m.name, modifier = Modifier.weight(1f), color = if (localId != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        Text(listOfNotNull(m.from, m.to ?: m.from?.let { "…" }).joinToString("–"), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (i.memberOf.isNotEmpty()) EmptyHint("Также участник: " + i.memberOf.joinToString(", "))
            }
            SectionCard("Мои прослушивания") {
                Facts(
                    listOfNotNull(
                        "Прослушиваний" to Fmt.grouped(a.plays.toLong()),
                        "Время" to Fmt.hours(a.totalMs),
                        vm.day(a.firstPlayed)?.let { "Впервые" to it },
                    ),
                )
                if (a.topTracks.isNotEmpty()) {
                    Text("Мои любимые треки", style = MaterialTheme.typography.titleSmall)
                    RankList(a.topTracks.take(10), color, onOpen = { vm.nav.open(Entity.Track(it.id)) }) { Fmt.plural(it.count.toLong(), "раз", "раза", "раз") }
                }
            }
            if (a.collaborators.isNotEmpty()) SectionCard("Связи · с кем больше совместных треков") {
                CollabGraph(vm, a, a.collaborators)
                EmptyHint("Толщина линии — число совместных треков в вашей истории. Нажмите на исполнителя, чтобы перейти.")
            }
            if (i != null && i.topTracks.isNotEmpty()) SectionCard("Популярные треки") {
                i.topTracks.forEachIndexed { n, t ->
                    Row(Modifier.fillMaxWidth().clickable { t.url?.let(vm.platform::openUrl) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${n + 1}", modifier = Modifier.width(28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        RemoteImage(vm, t.coverUrl, t.title, Modifier.size(36.dp), RoundedCornerShape(4.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            t.album?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
                        }
                        Text(minSec(t.durationSec), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (i != null && i.albums.isNotEmpty()) SectionCard("Дискография") {
                val types = i.albums.map { it.type }.distinct()
                var type by remember(id) { mutableStateOf(types.first()) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    types.forEach { t -> FilterChip(t == type, { type = t }, label = { Text("$t · ${i.albums.count { it.type == t }}") }) }
                }
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    i.albums.filter { it.type == type }.forEach { al ->
                        Column(Modifier.width(140.dp).clickable {
                            val localId = a.albums.firstOrNull { it.name.equals(al.title, true) }?.id
                            if (localId != null) vm.nav.open(Entity.Album(localId)) else al.url?.let(vm.platform::openUrl)
                        }) {
                            RemoteImage(vm, al.coverUrl, al.title, Modifier.size(140.dp), RoundedCornerShape(8.dp))
                            Text(al.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            al.releaseDate?.let { Text(it.take(4), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        }
                    }
                }
            }
            if (i != null && i.genres.size > 1) SectionCard("Жанры") {
                val total = i.genres.sumOf { it.second }.coerceAtLeast(1)
                RankList(
                    i.genres.map { (g, n) -> app.yearbook.analytics.Ranked(g, g, null, n.toLong()) }, color,
                ) { "${it.valueMs * 100 / total}%" }
                EmptyHint("Доля голосов слушателей MusicBrainz за каждый жанр.")
            }
        }
    }
}

/** Радиальный граф: исполнитель в центре, соавторы по кругу, толщина линии — число совместных треков. */
@Composable
private fun CollabGraph(vm: AppViewModel, center: LocalArtist, collabs: List<Collab>) {
    val line = MaterialTheme.colorScheme.primary
    val maxN = collabs.maxOf { it.tracks }.coerceAtLeast(1)
    BoxWithConstraints(Modifier.fillMaxWidth().height(340.dp)) {
        val w = maxWidth; val h = maxHeight
        val r = minOf(w, h) / 2 - 48.dp
        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            collabs.forEachIndexed { i, a ->
                val ang = 2 * PI * i / collabs.size - PI / 2
                val p = Offset(c.x + (r.toPx() * cos(ang)).toFloat(), c.y + (r.toPx() * sin(ang)).toFloat())
                drawLine(line.copy(alpha = 0.25f + 0.6f * a.tracks / maxN), c, p, strokeWidth = (1.5f + 10f * a.tracks / maxN).dp.toPx())
            }
        }
        @Composable
        fun Node(name: String, image: String?, x: androidx.compose.ui.unit.Dp, y: androidx.compose.ui.unit.Dp, big: Boolean, label: String?, onClick: (() -> Unit)?) {
            val size = if (big) 72.dp else 48.dp
            Column(
                Modifier.offset(x - 45.dp, y - size / 2).width(90.dp).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(shape = CircleShape, tonalElevation = 2.dp) { RemoteImage(vm, image, name, Modifier.size(size), CircleShape) }
                Text(name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                label?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        Node(center.name, center.imageUrl, w / 2, h / 2, true, null, null)
        collabs.forEachIndexed { i, a ->
            val ang = 2 * PI * i / collabs.size - PI / 2
            Node(
                a.name, a.imageUrl, w / 2 + r * cos(ang).toFloat(), h / 2 + r * sin(ang).toFloat(), false,
                Fmt.plural(a.tracks.toLong(), "трек", "трека", "треков"),
            ) { vm.nav.open(Entity.Artist(a.id)) }
        }
    }
}

// ---------------------------------------------------------------- Альбом

@Composable
fun AlbumPage(vm: AppViewModel, id: String, width: WidthClass) {
    var local by remember(id) { mutableStateOf<LocalAlbum?>(null) }
    var info by remember(id) { mutableStateOf<AlbumInfo?>(null) }
    LaunchedEffect(id) {
        val a = vm.localAlbum(id) ?: return@LaunchedEffect
        local = a
        info = runCatching { vm.graph.music.album(a.artists.firstOrNull()?.second.orEmpty(), a.name) }.getOrNull()
    }
    val color = CategoryColors.of(ActivityCategory.MUSIC)
    EntityScaffold(vm, "Альбом") {
        val a = local ?: return@EntityScaffold Loading()
        val i = info
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            HeroLayout(vm, width, i?.coverUrl ?: a.imageUrl, a.name) {
                Text(a.name, style = MaterialTheme.typography.headlineMedium)
                ArtistLinks(vm, a.artists)
                Facts(
                    listOfNotNull(
                        "Тип" to (i?.type ?: albumTypeName(a.type)),
                        (i?.releaseDate ?: a.releaseDate)?.let { "Выход" to it },
                        i?.genres?.takeIf { it.isNotEmpty() }?.let { "Жанр" to it.joinToString(", ") },
                        i?.label?.let { "Лейбл" to it },
                        i?.tracks?.takeIf { it.isNotEmpty() }?.let { t -> "Треков" to "${t.size} · ${minSec(t.sumOf { it.durationSec })}" },
                    ),
                )
            }
            ListenButtons(vm, listenLinks("${a.artists.firstOrNull()?.second.orEmpty()} ${a.name}", "https://open.spotify.com/album/${a.spotifyId}", i?.url), null)
            if (a.tracks.any { it.count > 0 }) SectionCard("Что я слушал") {
                RankList(a.tracks.filter { it.count > 0 }, color, onOpen = { vm.nav.open(Entity.Track(it.id)) }) { Fmt.plural(it.count.toLong(), "раз", "раза", "раз") }
            }
            if (i != null && i.tracks.isNotEmpty()) SectionCard("Треклист") {
                i.tracks.forEachIndexed { n, t ->
                    val mine = a.tracks.firstOrNull { it.name.equals(t.title, true) }
                    Row(
                        Modifier.fillMaxWidth().clickable { if (mine != null) vm.nav.open(Entity.Track(mine.id)) else t.url?.let(vm.platform::openUrl) }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${n + 1}", modifier = Modifier.width(28.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(t.title, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (mine != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
                        mine?.takeIf { it.count > 0 }?.let { Text("${it.count}× · ", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        Text(minSec(t.durationSec), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (n < i.tracks.lastIndex) HorizontalDivider()
                }
            }
        }
    }
}
