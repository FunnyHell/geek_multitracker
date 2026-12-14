package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.yearbook.collector.mal.MalDetails
import app.yearbook.collector.mal.MalRelated
import app.yearbook.collector.mal.MalSearchHit
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.MalRef
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import kotlinx.coroutines.launch

/** Открытый тайтл MAL. Стек: из карточки можно уйти в сиквел/первоисточник и вернуться «назад». */
typealias MalNav = app.yearbook.ui.EntityNav

private fun unitsWord(kind: MediaKind, n: Int) =
    if (kind == MediaKind.ANIME) Fmt.plural(n.toLong(), "серия", "серии", "серий") else Fmt.plural(n.toLong(), "глава", "главы", "глав")

/** Поиск по каталогу MAL прямо из приложения: найти, открыть карточку, добавить в список. */
@Composable
fun MalSearchCard(vm: AppViewModel, kind: MediaKind, nav: MalNav) {
    val scope = rememberCoroutineScope()
    var query by remember(kind) { mutableStateOf("") }
    var results by remember(kind) { mutableStateOf<List<MalSearchHit>?>(null) }
    var message by remember(kind) { mutableStateOf<String?>(null) }
    fun go() {
        if (query.isBlank()) return
        scope.launch {
            message = "…"
            runCatching { vm.malSearch(kind, query) }
                .onSuccess { results = it; message = null }
                .onFailure { message = "Ошибка: ${it.message}" }
        }
    }
    SectionCard(if (kind == MediaKind.ANIME) "Найти аниме" else "Найти мангу") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                query, { query = it }, singleLine = true, modifier = Modifier.weight(1f),
                label = { Text("Название (на любом языке MAL)") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { go() }),
            )
            IconButton(onClick = { go() }) { Icon(AppIcons.Search, "Искать") }
            if (results != null) IconButton(onClick = { results = null; query = "" }) { Icon(AppIcons.Close, "Очистить") }
        }
        StatusMessage(message)
        results?.let { list ->
            if (list.isEmpty()) EmptyHint("Ничего не найдено.")
            list.forEach { h ->
                val mine = vm.myListItem(kind, h.malId)
                Row(
                    Modifier.fillMaxWidth().clickable { nav.open(MalRef(kind, h.malId)) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RemoteImage(vm, h.imageUrl, null, Modifier.width(44.dp).aspectRatio(0.7f), RoundedCornerShape(6.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(
                                h.mediaType?.uppercase(), h.year?.toString(), h.units?.let { unitsWord(kind, it) },
                                h.mean?.let { "★ $it" }, mine?.let { "в списке: " + statusName(it.status).lowercase() },
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/** Карточка аниме/манги: обложка, статус, жанры, студии/авторы, оценки, связи и рекомендации. */
@Composable
fun MalDetailsPage(vm: AppViewModel, ref: MalRef, nav: MalNav, width: WidthClass) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = true,
        onBackCompleted = { nav.back() },
    )
    val scope = rememberCoroutineScope()
    var details by remember(ref) { mutableStateOf<MalDetails?>(null) }
    var error by remember(ref) { mutableStateOf<String?>(null) }
    var message by remember(ref) { mutableStateOf<String?>(null) }
    LaunchedEffect(ref) {
        runCatching { vm.malDetails(ref.kind, ref.malId) }.onSuccess { details = it }.onFailure { error = it.message }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { nav.back() }) { Icon(AppIcons.Back, "Назад") }
            Text(if (ref.kind == MediaKind.ANIME) "Аниме" else "Манга", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                vm.platform.openUrl("https://myanimelist.net/${if (ref.kind == MediaKind.ANIME) "anime" else "manga"}/${ref.malId}")
            }) { Text("На MAL ↗") }
        }
        val d = details
        if (d == null) {
            if (error != null) StatusMessage("Ошибка: $error") else Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            return@Column
        }
        val myList by (if (d.kind == MediaKind.ANIME) vm.malAnime else vm.malManga).collectAsState()
        val merge by vm.malMerge.collectAsState()
        val mine = myList.firstOrNull { it.malId == d.malId }
        val wide = width != WidthClass.COMPACT
        val cover = @Composable { m: Modifier -> RemoteImage(vm, d.imageUrl, d.title, m.aspectRatio(0.7f), RoundedCornerShape(12.dp)) }
        val head = @Composable {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(d.title, style = MaterialTheme.typography.headlineSmall)
                listOfNotNull(d.titleEn, d.titleJa).filter { it != d.title }.forEach {
                    Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    listOfNotNull(d.mediaType?.uppercase(), d.status, d.season ?: d.startDate?.take(4)).joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { d.genres.forEach { AssistChip(onClick = { vm.nav.open(app.yearbook.ui.Entity.Genre(if (d.kind == MediaKind.ANIME) app.yearbook.domain.GenreDomain.ANIME else app.yearbook.domain.GenreDomain.MANGA, it)) }, label = { Text(it) }) } }
                // Наличие в списке и добавление.
                if (mine != null) {
                    Text(
                        "В моём списке: ${statusName(mine.status).lowercase()} · ${mine.progress}${mine.total?.let { " / $it" } ?: ""}",
                        color = MaterialTheme.colorScheme.primary,
                    )
                    val rk = if (d.kind == MediaKind.ANIME) app.yearbook.collector.RatedKind.ANIME else app.yearbook.collector.RatedKind.MANGA
                    val ratings = rememberRatings(vm, rk)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Моя оценка", style = MaterialTheme.typography.bodyMedium)
                        RatingButton(ratings[mine.mediaId] ?: 0, { vm.rate(rk, mine.mediaId, it) }, fallback = mine.score, fallbackLabel = " MAL")
                        if (mine.status != MalListStatus.DROPPED) ProgressStepper(mine.progress, mine.total, enabled = true) { n ->
                            scope.launch { message = "…"; message = runCatching { vm.malSetProgress(mine, n) }.getOrElse { "Ошибка: ${it.message}" } }
                        }
                    }
                    var statusMenu by remember { mutableStateOf(false) }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            TextButton(onClick = { statusMenu = true }) { Text("Сменить статус") }
                            DropdownMenu(statusMenu, { statusMenu = false }) {
                                statusesOf(d.kind).filter { it != mine.status }.forEach { st ->
                                    DropdownMenuItem(text = { Text(statusName(st)) }, onClick = {
                                        statusMenu = false
                                        scope.launch { message = "…"; message = runCatching { vm.malSetStatus(mine, st) }.getOrElse { "Ошибка: ${it.message}" } }
                                    })
                                }
                            }
                        }
                        // Запись из MAL отсюда не удаляем: её убирают на сайте.
                        if (mine.isLocal && merge.none { it.here.mediaId == mine.mediaId && it.mal != null }) {
                            var confirm by remember { mutableStateOf(false) }
                            TextButton(onClick = {
                                if (!confirm) confirm = true
                                else scope.launch { message = runCatching { vm.malRemove(mine) }.getOrElse { "Ошибка: ${it.message}" } }
                            }) { Text(if (confirm) "Точно убрать вместе с отметками?" else "Убрать из списка") }
                        }
                    }
                } else {
                    var open by remember { mutableStateOf(false) }
                    Box {
                        Button(onClick = { open = true }) { Text("Добавить в список") }
                        DropdownMenu(open, { open = false }) {
                            val options = if (d.kind == MediaKind.ANIME) listOf(MalListStatus.PLAN_TO_WATCH, MalListStatus.WATCHING, MalListStatus.COMPLETED)
                            else listOf(MalListStatus.PLAN_TO_READ, MalListStatus.READING, MalListStatus.COMPLETED)
                            options.forEach { st ->
                                DropdownMenuItem(text = { Text(statusName(st)) }, onClick = {
                                    open = false
                                    scope.launch { message = "…"; message = runCatching { vm.malAddToList(d, st) }.getOrElse { "Ошибка: ${it.message}" } }
                                })
                            }
                        }
                    }
                }
                StatusMessage(message)
            }
        }
        if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                cover(Modifier.width(220.dp))
                Box(Modifier.weight(1f)) { head() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                cover(Modifier.width(120.dp))
                Column(Modifier.weight(1f)) {
                    Text(d.title, style = MaterialTheme.typography.titleLarge)
                    Text(listOfNotNull(d.mediaType?.uppercase(), d.status).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    d.mean?.let { Text("★ $it", style = MaterialTheme.typography.headlineSmall) }
                }
            }
            head()
        }

        SectionCard("Оценки и цифры") {
            Facts(
                listOfNotNull(
                    d.mean?.let { "Оценка" to "$it / 10" + (d.scoredBy?.let { n -> " (${Fmt.grouped(n)} оценок)" } ?: "") },
                    d.rank?.let { "Место в рейтинге" to "#${Fmt.grouped(it)}" },
                    d.popularity?.let { "Популярность" to "#${Fmt.grouped(it)}" },
                    d.members?.let { "В списках" to Fmt.grouped(it) },
                    d.episodes?.let { "Серий" to "$it" + (d.episodeSec?.let { s -> " × ${s / 60} мин · всего ${Fmt.hours(it * s * 1000L)}" } ?: "") },
                    d.chapters?.let { "Глав" to "$it" },
                    d.volumes?.let { "Томов" to "$it" },
                    (d.startDate ?: "").let { s -> if (s.isBlank()) null else "Выход" to (s + (d.endDate?.let { e -> " — $e" } ?: "")) },
                    d.source?.let { "Первоисточник" to it },
                    d.ageRating?.let { "Возрастной рейтинг" to it },
                    (if (d.kind == MediaKind.ANIME) "Студия" else "Авторы").let { k -> d.creators.takeIf { it.isNotEmpty() }?.let { k to it.joinToString(", ") } },
                    d.serialization.takeIf { it.isNotEmpty() }?.let { "Журнал" to it.joinToString(", ") },
                ),
            )
            if (d.rankings.isNotEmpty()) {
                Text("Места в рейтингах (AniList)", style = MaterialTheme.typography.titleSmall)
                d.rankings.forEach { Text("🏆 $it", style = MaterialTheme.typography.bodyMedium) }
            }
            EmptyHint("Наград (премий) открытые API не отдают — вместо них места в рейтингах MAL и AniList.")
        }

        d.synopsis?.let { SectionCard("Описание") { Text(it, style = MaterialTheme.typography.bodyMedium) } }

        if (d.related.isNotEmpty()) {
            SectionCard("Связи") {
                d.related.groupBy { it.relation }.forEach { (rel, items) ->
                    Text(rel, style = MaterialTheme.typography.titleSmall)
                    items.forEach { r -> RelatedRow(vm, r, nav) }
                }
            }
        }
        if (d.recommendations.isNotEmpty()) {
            SectionCard("Похожее (рекомендации MAL)") {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    d.recommendations.forEach { r ->
                        Column(Modifier.width(110.dp).clickable { nav.open(MalRef(r.kind, r.malId)) }) {
                            RemoteImage(vm, r.imageUrl, r.title, Modifier.fillMaxWidth().aspectRatio(0.7f), RoundedCornerShape(8.dp))
                            Text(r.title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun RelatedRow(vm: AppViewModel, r: MalRelated, nav: MalNav) {
    val mine = vm.myListItem(r.kind, r.malId)
    Row(
        Modifier.fillMaxWidth().clickable { nav.open(MalRef(r.kind, r.malId)) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteImage(vm, r.imageUrl, null, Modifier.width(36.dp).aspectRatio(0.7f), RoundedCornerShape(4.dp))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                (if (r.kind == MediaKind.ANIME) "Аниме" else "Манга") + (mine?.let { " · в списке: " + statusName(it.status).lowercase() } ?: ""),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun Facts(rows: List<Pair<String, String>>) {
    rows.forEach { (k, v) ->
        Row(Modifier.fillMaxWidth()) {
            Text(k, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.widthIn(min = 150.dp).padding(end = 12.dp))
            Text(v, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        }
    }
}

/** Блок «об игре» в карточке игры: обложка, платформы, жанры, разработчик, издатель, оценки. */
@Composable
fun GameInfoSection(vm: AppViewModel, gameId: String) {
    var info by remember(gameId) { mutableStateOf<app.yearbook.collector.metadata.GameInfo?>(null) }
    var loading by remember(gameId) { mutableStateOf(true) }
    LaunchedEffect(gameId) { info = runCatching { vm.gameInfo(gameId) }.getOrNull(); loading = false }
    val g = info
    if (g == null) {
        if (loading) Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
        return
    }
    if (g.imageUrl != null) RemoteImage(vm, g.imageUrl, g.title, Modifier.fillMaxWidth().widthIn(max = 640.dp).aspectRatio(460f / 215f), RoundedCornerShape(12.dp))
    SectionCard("Об игре") {
        if (g.genres.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            g.genres.forEach { AssistChip(onClick = { vm.nav.open(app.yearbook.ui.Entity.Genre(app.yearbook.domain.GenreDomain.GAME, it)) }, label = { Text(it) }) }
        }
        Facts(
            listOfNotNull(
                g.platforms.takeIf { it.isNotEmpty() }?.let { "Платформы" to it.joinToString(", ") },
                g.developers.takeIf { it.isNotEmpty() }?.let { "Разработчик" to it.joinToString(", ") },
                g.publishers.takeIf { it.isNotEmpty() }?.let { "Издатель" to it.joinToString(", ") },
                g.releaseDate?.let { "Выход" to it },
                g.achievements?.let { "Достижений" to "$it" },
            ) + g.ratings,
        )
        if (g.features.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { g.features.forEach { AssistChip(onClick = {}, label = { Text(it) }) } }
        }
        g.description?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            EmptyHint("Источник: ${g.source}. Наград эти сервисы не отдают.")
            g.storeUrl?.let { u -> OutlinedButton(onClick = { vm.platform.openUrl(u) }) { Text("Открыть ↗") } }
        }
    }
}
