package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.Settings
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class YtRow(val source: String, val videoId: String?, val title: String, val channel: String?, val at: Long, val sec: Long?)

/** YouTube внутри раздела «Кино»: время, каналы, последние ролики и способы сбора. */
@Composable
fun YouTubePanel(vm: AppViewModel) {
    val dashboard by vm.dashboard.collectAsState()
    val s = dashboard?.stats
    val color = app.yearbook.ui.theme.SourceColors.YouTube
    var version by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf<List<YtRow>>(emptyList()) }
    LaunchedEffect(version, dashboard) {
        recent = withContext(Dispatchers.Default) {
            vm.graph.sql.query(
                "SELECT source, video_id, title, channel, watched_at, duration_sec FROM yt_watch WHERE is_deleted = 0 AND source <> 'YTM' ORDER BY watched_at DESC LIMIT 30",
            ) { YtRow(it.string(0)!!, it.string(1), it.string(2)!!, it.string(3), it.long(4)!!, it.long(5)) }
        }
    }
    if (s != null && s.videoMs > 0) {
        Column {
            Text(Fmt.hours(s.videoMs), style = NumberStyle)
            Text("на YouTube за период · YouTube Music — в разделе «Музыка»", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (s.topChannels.isNotEmpty()) SectionCard("Каналы") {
            RankList(s.topChannels.take(15), color) { Fmt.hours(it.valueMs) }
        }
    }
    SourcesCard(vm) { version++ }
    if (recent.isNotEmpty()) SectionCard("Недавно") {
        recent.forEach { r ->
            Row(
                Modifier.fillMaxWidth().clickable(enabled = r.videoId != null) {
                    vm.platform.openUrl(if (r.source == "YTM") "https://music.youtube.com/watch?v=${r.videoId}" else "https://www.youtube.com/watch?v=${r.videoId}")
                }.padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(r.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(if (r.source == "YTM") "YouTube Music" else "YouTube", r.channel).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                    )
                }
                Text(
                    listOfNotNull(r.sec?.let { Fmt.hours(it * 1000) }, Fmt.date(Calendar.localDate(r.at, vm.graph.clock.utcOffsetMinutes(r.at)))).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SourcesCard(vm: AppViewModel, onChanged: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var live by remember { mutableStateOf(vm.setting(Settings.COLLECT_YOUTUBE)?.toBooleanStrictOrNull() ?: true) }
    var help by remember { mutableStateOf(false) }
    SectionCard("Откуда берутся данные") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Отслеживать сейчас")
                EmptyHint(
                    if (vm.platform.isDesktop) "ПК: по заголовку вкладки браузера. Ролик — пока вкладка активна, YouTube Music — и в фоне. Пауза не видна, так что это оценка сверху."
                    else "Android: что играет в приложениях YouTube и YouTube Music, без пауз. Нужен доступ к уведомлениям — сами уведомления не читаются.",
                )
            }
            Switch(live, {
                live = it
                vm.saveSetting(Settings.COLLECT_YOUTUBE, it.toString())
                vm.platform.reloadCollectors()
            })
        }
        vm.platform.hasMediaAccess?.let { has ->
            if (!has) OutlinedButton(onClick = { vm.platform.requestMediaAccess() }) { Text("Дать доступ: Yearbook: YouTube") }
            else EmptyHint("Доступ к медиасессиям есть.")
        }
        Text("Вся история — из Google Takeout", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = !busy, onClick = {
                scope.launch {
                    val text = vm.platform.pickTextFile("watch-history.json", "json") ?: return@launch
                    busy = true
                    status = withContext(Dispatchers.Default) {
                        runCatching { vm.graph.youtube.importTakeout(text) }.fold({ "Добавлено просмотров: ${Fmt.grouped(it.toLong())}" }, { "Ошибка: ${it.message}" })
                    }
                    busy = false
                    onChanged()
                }
            }) { Text("Импорт watch-history.json") }
            TextButton(onClick = { help = !help }) { Text(if (help) "Скрыть" else "Как получить файл") }
        }
        if (help) {
            Step(1, "takeout.google.com → «Отменить выбор» → отметьте только «YouTube и YouTube Music»")
            Step(2, "«Все данные YouTube включены» → оставьте только «история»; «Несколько форматов» → история: JSON")
            Step(3, "Создайте экспорт, скачайте архив и распакуйте: …/YouTube и YouTube Music/история/watch-history.json")
            LinkButton(vm, "Открыть Google Takeout", "https://takeout.google.com/")
            EmptyHint("На ПК файл можно просто перетащить в окно приложения.")
            EmptyHint("В Takeout нет длительности: каждый просмотр считается как 4 минуты. Повторный импорт не создаёт дублей.")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(status)
    }
}
