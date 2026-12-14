package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.yearbook.domain.MediaKind
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SearchHit
import app.yearbook.ui.WidthClass
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

/** Страница открытой сущности поверх раздела. Возвращает false, если открытых страниц нет. */
@Composable
fun EntityHost(vm: AppViewModel, width: WidthClass): Boolean {
    val e = vm.nav.current ?: return false
    when (e) {
        is Entity.Mal -> MalDetailsPage(vm, e, vm.nav, width)
        is Entity.MalMedia -> {
            val ref = remember(e) { vm.malRefOf(e.mediaId) }
            if (ref != null) MalDetailsPage(vm, ref, vm.nav, width) else EntityScaffold(vm, "Тайтл") { EmptyHint("Тайтл не найден в базе") }
        }
        is Entity.Game -> EntityScaffold(vm, "Игра") { GameDetailPane(vm, e.id) }
        is Entity.Track -> TrackPage(vm, e.id, width)
        is Entity.Artist -> ArtistPage(vm, e.id, width)
        is Entity.Album -> AlbumPage(vm, e.id, width)
        is Entity.Genre -> androidx.compose.runtime.key(e) { EntityScaffold(vm, "Жанр · ${e.name}") { GenreScreen(vm, e, width) } }
        is Entity.YtMatch -> androidx.compose.runtime.key(e) { EntityScaffold(vm, "Что это за трек?") { YtMatchScreen(vm, e.title, e.channel) } }
        is Entity.Movie -> MoviePage(vm, e, width)
        Entity.Gacha -> EntityScaffold(vm, "Крутки") { GachaScreen(vm, width) }
        Entity.Deadlock -> EntityScaffold(vm, "Deadlock") { DeadlockScreen(vm, width) }
        is Entity.DeadlockPlayer -> androidx.compose.runtime.key(e) { EntityScaffold(vm, "Deadlock · игрок") { DeadlockScreen(vm, width, e.accountId) } }
        is Entity.Friends -> EntityScaffold(vm, "Друзья") { FriendsScreen(vm, width) }
        is Entity.MalMerge -> EntityScaffold(vm, "Список здесь и в MyAnimeList") { MalMergeScreen(vm) }
        is Entity.Compare -> EntityScaffold(vm, "Сравнение компании") { CompareScreen(vm, e.nicks, width) }
        is Entity.Friend -> androidx.compose.runtime.key(e) { EntityScaffold(vm, e.nick) { FriendPage(vm, e.nick, width) } }
        is Entity.Search -> SearchPage(vm, e.query)
    }
    return true
}

/** Шапка «← Заголовок» и системное «Назад» для страниц сущностей. */
@Composable
fun EntityScaffold(vm: AppViewModel, title: String, actions: @Composable () -> Unit = {}, content: @Composable () -> Unit) {
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = true,
        onBackCompleted = { vm.nav.back() },
    )
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)) {
            IconButton(onClick = { vm.nav.back() }) { Icon(AppIcons.Back, "Назад") }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        Box(Modifier.fillMaxSize()) { content() }
    }
}

@Composable
fun Loading() = Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }

/** Общий поиск: свои данные сразу, каталоги (MAL, TMDB) — с задержкой ввода. */
@Composable
fun SearchPage(vm: AppViewModel, initial: String) {
    var query by remember { mutableStateOf(initial) }
    var local by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var remote by remember { mutableStateOf<List<SearchHit>?>(null) }
    var filter by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        local = vm.searchLocal(query)
        remote = null
        if (query.trim().length < 2) return@LaunchedEffect
        delay(500)
        remote = vm.searchCatalogs(query)
    }
    EntityScaffold(vm, "Поиск") {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                leadingIcon = { Icon(AppIcons.Search, null) },
                placeholder = { Text("Игра, аниме, манга, фильм, трек, исполнитель…") },
            )
            val all = local + remote.orEmpty()
            val kinds = all.map { it.kind }.distinct()
            if (kinds.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, label = { Text("Всё") })
                kinds.forEach { k -> FilterChip(filter == k, { filter = if (filter == k) null else k }, label = { Text(k) }) }
            }
            val shownLocal = local.filter { filter == null || it.kind == filter }
            if (shownLocal.isNotEmpty()) Text("У вас", style = MaterialTheme.typography.titleSmall)
            shownLocal.forEach { HitRow(vm, it) }
            val r = remote
            if (query.trim().length >= 2) {
                Text("В каталогах", style = MaterialTheme.typography.titleSmall)
                when {
                    r == null -> Loading()
                    r.isEmpty() -> EmptyHint("Ничего не найдено")
                    else -> r.filter { filter == null || it.kind == filter }.forEach { HitRow(vm, it) }
                }
                if (r != null) catalogErrors.collectAsState().value.forEach { EmptyHint("Не ответил каталог — $it") }
            } else if (local.isEmpty()) EmptyHint("Начните вводить название")
        }
    }
}

@Composable
private fun HitRow(vm: AppViewModel, h: SearchHit) {
    Row(
        Modifier.fillMaxWidth().clickable { vm.nav.open(h.entity) }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RemoteImage(vm, h.imageUrl, h.title, Modifier.size(44.dp), RoundedCornerShape(6.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(h.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(h.kind, h.note).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider()
}

/** Ошибки каталогов последнего поиска — показываются под результатами, а не глотаются молча. */
internal val catalogErrors = kotlinx.coroutines.flow.MutableStateFlow<List<String>>(emptyList())

internal suspend fun AppViewModel.searchCatalogs(query: String): List<SearchHit> = coroutineScope {
    val errors = java.util.Collections.synchronizedList(mutableListOf<String>())
    fun <T> safe(name: String, r: Result<List<T>>) = r.getOrElse { errors += "$name: ${it.message ?: it::class.simpleName}"; emptyList() }
    val anime = async { safe("Аниме", runCatching { malSearch(MediaKind.ANIME, query) }) }
    val manga = async { safe("Манга", runCatching { malSearch(MediaKind.MANGA, query) }) }
    val movies = async { safe("TMDB", runCatching { tmdbSearch(query) }) }
    val a = anime.await(); val m = manga.await(); val f = movies.await()
    catalogErrors.value = errors.distinct()
    a.take(6).map { SearchHit(Entity.Mal(MediaKind.ANIME, it.malId), it.title, "Аниме", it.imageUrl) } +
        m.take(6).map { SearchHit(Entity.Mal(MediaKind.MANGA, it.malId), it.title, "Манга", it.imageUrl) } +
        f.take(8)
}
