package app.yearbook.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.yearbook.collector.mal.MalChoice
import app.yearbook.collector.mal.MalListItem
import app.yearbook.collector.mal.MalMergeItem
import app.yearbook.core.Calendar
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import kotlinx.coroutines.launch

internal fun statusesOf(kind: MediaKind): List<MalListStatus> =
    if (kind == MediaKind.ANIME) listOf(MalListStatus.WATCHING, MalListStatus.PLAN_TO_WATCH, MalListStatus.ON_HOLD, MalListStatus.COMPLETED, MalListStatus.DROPPED)
    else listOf(MalListStatus.READING, MalListStatus.PLAN_TO_READ, MalListStatus.ON_HOLD, MalListStatus.COMPLETED, MalListStatus.DROPPED)

/** Приглашение разобрать расхождения; не показывается, если их нет. */
@Composable
internal fun MalMergeBanner(vm: AppViewModel) {
    val items by vm.malMerge.collectAsState()
    if (items.isEmpty()) return
    val disputes = items.count { it.mal != null }
    val onlyHere = items.size - disputes
    SectionCard("Список здесь и в MyAnimeList") {
        Text(
            listOfNotNull(
                if (disputes > 0) Fmt.plural(disputes.toLong(), "тайтл расходится", "тайтла расходятся", "тайтлов расходятся") else null,
                if (onlyHere > 0) Fmt.plural(onlyHere.toLong(), "есть только здесь", "есть только здесь", "есть только здесь") else null,
            ).joinToString(" · "),
        )
        Button(onClick = { vm.nav.open(Entity.MalMerge) }) { Text("Выбрать, что оставить") }
    }
}

/** Выбор по каждому тайтлу, который разошёлся с MAL. Ничего не меняется, пока не нажато «Применить». */
@Composable
fun MalMergeScreen(vm: AppViewModel) {
    val items by vm.malMerge.collectAsState()
    val scope = rememberCoroutineScope()
    val chosen = remember { mutableStateMapOf<String, MalChoice>() }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val disputes = items.filter { it.mal != null }
    val onlyHere = items.filter { it.mal == null }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        StatusMessage(message)
        if (items.isEmpty()) { EmptyHint("Расхождений нет: список здесь и в MyAnimeList совпадает."); return@Column }
        EmptyHint("Совпавшие тайтлы уже объединены. По остальным выберите, чему верить. Серии, отмеченные в обоих списках, в статистике не задваиваются.")

        if (disputes.isNotEmpty()) SectionCard("Расходятся · ${disputes.size}") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    disputes.forEach { chosen[it.here.mediaId] = if (it.here.progress > it.mal!!.progress) MalChoice.HERE else MalChoice.MAL }
                }) { Text("Где больше") }
                OutlinedButton(onClick = { disputes.forEach { chosen[it.here.mediaId] = MalChoice.HERE } }) { Text("Всё отсюда") }
                OutlinedButton(onClick = { disputes.forEach { chosen[it.here.mediaId] = MalChoice.MAL } }) { Text("Всё из MAL") }
            }
            disputes.forEach { d ->
                Column(Modifier.padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(d.here.title, style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Side(vm, "Здесь", d.here, chosen[d.here.mediaId] == MalChoice.HERE, Modifier.weight(1f)) { chosen[d.here.mediaId] = MalChoice.HERE }
                        Side(vm, "MyAnimeList", d.mal!!, chosen[d.here.mediaId] == MalChoice.MAL, Modifier.weight(1f)) { chosen[d.here.mediaId] = MalChoice.MAL }
                    }
                }
            }
        }

        if (onlyHere.isNotEmpty()) SectionCard("Есть только здесь · ${onlyHere.size}") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onlyHere.forEach { chosen[it.here.mediaId] = MalChoice.HERE } }) { Text("Все добавить в MAL") }
                OutlinedButton(onClick = { onlyHere.forEach { chosen[it.here.mediaId] = MalChoice.KEEP_HERE } }) { Text("Все оставить здесь") }
            }
            onlyHere.forEach { d ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(d.here.title, style = MaterialTheme.typography.titleSmall)
                    Text(describe(d.here), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(chosen[d.here.mediaId] == MalChoice.HERE, { chosen[d.here.mediaId] = MalChoice.HERE }, { Text("Добавить в MAL") })
                        FilterChip(chosen[d.here.mediaId] == MalChoice.KEEP_HERE, { chosen[d.here.mediaId] = MalChoice.KEEP_HERE }, { Text("Оставить только здесь") })
                    }
                }
            }
        }

        val ready: List<Pair<MalMergeItem, MalChoice>> = items.mapNotNull { i -> chosen[i.here.mediaId]?.let { i to it } }
        val toMal = ready.count { it.second == MalChoice.HERE }
        if (toMal > 0) EmptyHint("В ваш список на MyAnimeList запишется: ${Fmt.plural(toMal.toLong(), "тайтл", "тайтла", "тайтлов")}.")
        Button(
            enabled = ready.isNotEmpty() && !busy,
            onClick = {
                busy = true
                scope.launch {
                    message = runCatching { vm.malResolve(ready) }.getOrElse { "Ошибка: ${it.message}" }
                    chosen.clear()
                    busy = false
                }
            },
        ) { Text(if (busy) "Применяю…" else "Применить · ${ready.size} из ${items.size}") }
    }
}

private fun describe(i: MalListItem): String {
    val unit = if (i.kind == MediaKind.ANIME) "сер." else "гл."
    return "${statusName(i.status)} · ${i.progress}${i.total?.let { " / $it" } ?: ""} $unit"
}

@Composable
private fun Side(vm: AppViewModel, title: String, item: MalListItem, selected: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.selectable(selected, onClick = onSelect),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) scheme.primaryContainer else scheme.surfaceVariant,
        border = if (selected) BorderStroke(2.dp, scheme.primary) else null,
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp), horizontalAlignment = Alignment.Start) {
            Text((if (selected) "✓ " else "") + title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            Text(describe(item), style = MaterialTheme.typography.bodyMedium)
            val day = Calendar.localDate(item.updatedAtMs, vm.graph.clock.utcOffsetMinutes(item.updatedAtMs))
            Text("изменено ${Fmt.date(day)}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
