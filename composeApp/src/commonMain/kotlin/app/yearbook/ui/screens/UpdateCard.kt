package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.Settings
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.UpdateState

private fun installLabel(vm: AppViewModel, s: UpdateState) = when {
    s.progress == null -> if (s.release?.let(vm.platform::canInstall) == true) "Обновить" else "Скачать"
    s.progress < 1f -> "Скачиваю ${(s.progress * 100).toInt()}%"
    else -> "Устанавливаю…"
}

/** Что произойдёт по кнопке. */
private fun installHint(vm: AppViewModel, s: UpdateState) = when {
    s.release?.let(vm.platform::canInstall) == true -> "Yearbook закроется, обновится и откроется снова. Данные и настройки останутся."
    vm.platform.isDesktop -> "Откроется страница загрузки. Новая версия ставится поверх этой, данные останутся."
    else -> "APK скачается в браузере. Откройте его, и он установится поверх этой версии, данные останутся."
}

/** Настройки → «Обновления». */
@Composable
internal fun UpdateCard(vm: AppViewModel) {
    val s by vm.update.state.collectAsState()
    var auto by remember { mutableStateOf(vm.update.updates.auto) }
    val current = vm.update.updates.current
    SectionCard("Обновления") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(current?.let { "Версия $it" } ?: "Сборка для разработки", style = MaterialTheme.typography.bodyLarge)
            if (current == null) { EmptyHint("Обновления приходят только в выпущенные версии."); return@Column }
            s.release?.let { r ->
                Text("Вышла версия ${r.version}", style = MaterialTheme.typography.titleSmall)
                EmptyHint(installHint(vm, s))
            }
            s.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                s.release?.let { r ->
                    Button(enabled = s.progress == null, onClick = vm.update::install) { Text(installLabel(vm, s)) }
                    TextButton(onClick = { vm.platform.openUrl(r.pageUrl) }) { Text("Что нового") }
                }
                OutlinedButton(enabled = !s.checking && s.progress == null, onClick = vm.update::check) {
                    Text(if (s.checking) "Проверяю…" else "Проверить обновления")
                }
            }
            StatusMessage(s.message)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Проверять новые версии автоматически", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(auto, { auto = it; vm.graph.settings[Settings.UPDATE_AUTO] = it.toString() })
            }
        }
    }
}

/** Плашка поверх любого экрана: вышла новая версия. «Позже» скрывает её до следующего запуска. */
@Composable
internal fun UpdateBanner(vm: AppViewModel) {
    val s by vm.update.state.collectAsState()
    var hidden by remember { mutableStateOf<String?>(null) }
    val release = s.release?.takeIf { it.version != hidden } ?: return
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.large, shadowElevation = 6.dp, modifier = Modifier.widthIn(max = 420.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Вышла версия ${release.version}", style = MaterialTheme.typography.titleSmall)
            Text(s.message ?: installHint(vm, s), style = MaterialTheme.typography.bodyMedium)
            s.progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.progress == null) TextButton(onClick = { hidden = release.version }) { Text("Позже") }
                Button(enabled = s.progress == null, onClick = vm.update::install) { Text(installLabel(vm, s)) }
            }
        }
    }
}
