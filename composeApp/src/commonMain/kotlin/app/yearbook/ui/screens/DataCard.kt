package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.backup.BackupInfo
import app.yearbook.backup.BackupManager
import app.yearbook.core.Calendar
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun mb(bytes: Long) = if (bytes < 1_048_576) "${bytes / 1024} КБ" else "${(bytes * 10 / 1_048_576) / 10.0} МБ"

/** Настройки → «Данные»: кэш ответов каталогов и копии базы. */
@Composable
fun DataCard(vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var cache by remember { mutableLongStateOf(0) }
    var list by remember { mutableStateOf<List<BackupInfo>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    var auto by remember { mutableStateOf(vm.backups.autoEnabled) }
    var keep by remember { mutableIntStateOf(vm.backups.keep) }
    LaunchedEffect(version) {
        withContext(Dispatchers.Default) {
            cache = vm.graph.metaCache.sizeBytes()
            list = vm.backups.list()
        }
    }
    fun bg(block: () -> String) {
        scope.launch {
            status = withContext(Dispatchers.Default) { runCatching(block).getOrElse { "Ошибка: ${it.message}" } }
            version++
        }
    }
    SectionCard("Данные: кэш и копии") {
        Text("Кэш каталогов: ${mb(cache)}", style = MaterialTheme.typography.titleSmall)
        EmptyHint("Ответы MAL, TMDB, Deezer, MusicBrainz, Википедии, LRCLIB и переводы — чтобы не ходить в сеть повторно. Чистка ничего не ломает: данные скачаются заново.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { bg { vm.graph.metaCache.clear(olderThanMs = 30 * Calendar.DAY_MS); "Удалено старше 30 дней" } }) { Text("Удалить старое") }
            TextButton(onClick = { bg { vm.graph.metaCache.clear(); "Кэш очищен" } }) { Text("Очистить всё") }
        }

        val dir = vm.platform.backupDir
        Text("Копии базы", style = MaterialTheme.typography.titleSmall)
        if (dir == null) {
            EmptyHint("На этой платформе копии пока не поддерживаются.")
        } else {
            EmptyHint("Полная копия всей истории в один файл. Хранится на этом устройстве: $dir")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { bg { val b = vm.backups.backup(dir); "Готово: ${b.path.substringAfterLast('/')}" } }) { Text("Сделать копию сейчас") }
                if (vm.platform.isDesktop) TextButton(onClick = { vm.platform.openFolder(dir) }) { Text("Открыть папку") }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Автокопия раз в неделю")
                    EmptyHint("Хранить последних: $keep")
                }
                TextButton(onClick = { keep = (keep - 1).coerceAtLeast(1); vm.saveSetting(BackupManager.KEEP, keep.toString()) }) { Text("−") }
                TextButton(onClick = { keep = (keep + 1).coerceAtMost(50); vm.saveSetting(BackupManager.KEEP, keep.toString()) }) { Text("+") }
                Switch(auto, { auto = it; vm.saveSetting(BackupManager.AUTO, it.toString()) })
            }
            list.forEach { b ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        Fmt.date(Calendar.localDate(b.at, vm.graph.clock.utcOffsetMinutes(b.at))) + " · " + mb(b.bytes),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { bg { vm.backups.delete(b); "Копия удалена" } }) { Text("Удалить") }
                }
            }
            EmptyHint("Восстановление: закройте Yearbook (и демон в трее) и замените файл базы копией. Копию на сервер добавим вместе с аккаунтами.")
        }
        StatusMessage(status)
    }
}
