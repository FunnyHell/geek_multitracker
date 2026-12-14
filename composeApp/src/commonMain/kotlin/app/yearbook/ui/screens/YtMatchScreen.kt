package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import app.yearbook.collector.youtube.TitleReader
import app.yearbook.collector.youtube.TrackCandidate
import app.yearbook.collector.youtube.YtMusicTitle
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Выбор трека для названия из YouTube Music: своя история и каталог Deezer. */
@Composable
fun YtMatchScreen(vm: AppViewModel, title: String, channel: String) {
    val scope = rememberCoroutineScope()
    val bare = remember(title) { TitleReader.clean(title) }
    val first = if (channel.isBlank()) bare else "$channel $bare"
    var query by rememberSaveable { mutableStateOf(first) }
    var found by remember { mutableStateOf<List<TrackCandidate>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(query) {
        delay(400)
        if (query.isBlank()) { found = emptyList(); return@LaunchedEffect }
        found = null; error = null
        try {
            val list = withContext(Dispatchers.Default) { vm.graph.ytMusic.search(query) }
            // Канал — не всегда артист (сборник, концерт): тогда ищем по одному названию.
            if (list.isEmpty() && query == first && first != bare) query = bare else found = list
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message ?: "каталог недоступен"
        }
    }
    fun act(block: suspend () -> Unit) {
        scope.launch {
            runCatching { withContext(Dispatchers.Default) { block() } }.onSuccess { vm.nav.back() }.onFailure { error = it.message ?: "не сохранилось" }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (channel.isNotBlank()) Text(channel, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Артист и название") }, singleLine = true)
        OutlinedButton(onClick = { act { vm.graph.ytMusic.ignore(title, channel) } }) { Text("Это не музыка") }
        error?.let { StatusMessage("Ошибка: $it") }
        val list = found
        when {
            error != null -> Unit
            list == null -> Loading()
            list.isEmpty() -> EmptyHint("Ничего не нашлось. Попробуйте другое написание.")
            else -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                list.forEach { c -> CandidateRow(vm, c) { act { vm.graph.ytMusic.choose(title, channel, c) } } }
            }
        }
    }
}

@Composable
private fun CandidateRow(vm: AppViewModel, c: TrackCandidate, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        RemoteImage(vm, c.coverUrl, null, Modifier.size(44.dp))
        Column(Modifier.weight(1f)) {
            Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(c.artists.joinToString(", "), c.album).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (c.trackId != null) Text("Уже есть в вашей истории", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        }
        Text("${c.durationSec / 60}:${(c.durationSec % 60).toString().padStart(2, '0')}", style = MaterialTheme.typography.labelLarge)
    }
}

/** На странице трека: под какими названиями он звучал в YouTube Music, с возможностью исправить. */
@Composable
internal fun YtTitlesCard(vm: AppViewModel, trackId: String, version: Any?) {
    var titles by remember(trackId) { mutableStateOf<List<YtMusicTitle>>(emptyList()) }
    LaunchedEffect(trackId, version) { titles = withContext(Dispatchers.Default) { vm.graph.ytMusic.titlesOf(trackId) } }
    if (titles.isEmpty()) return
    SectionCard("В YouTube Music") {
        titles.forEach { t ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(listOf(t.title, t.channel).filter { it.isNotBlank() }.joinToString(" — "), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        Fmt.plural(t.plays.toLong(), "прослушивание", "прослушивания", "прослушиваний") + " · " + Fmt.hours(t.totalMs),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { vm.nav.open(Entity.YtMatch(t.title, t.channel)) }) { Text("Это другой трек") }
            }
        }
    }
}
