package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.domain.AppCategory
import app.yearbook.ui.AppAssignment
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel

/**
 * Плашка в углу: «Новая программа: X» — сразу отметить как игру, читалку, приложение или привычку.
 * Показывается, пока есть неразобранные новые программы; «Не отслеживать» больше о ней не спросит.
 */
@Composable
fun NewAppsBanner(vm: AppViewModel, modifier: Modifier = Modifier) {
    val pending by vm.newApps.collectAsState()
    val habits by vm.habits.collectAsState()
    val app = pending.firstOrNull() ?: return
    var menu by remember(app.packageName) { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.large,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        modifier = modifier.widthIn(max = 400.dp).fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        if (pending.size > 1) "Новые программы · ${pending.size}" else "Новая программа",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(app.label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val hint = when {
                        app.isGame -> "Похоже на игру — отслеживать время?"
                        app.isManga -> "Похоже на читалку манги — отслеживать время?"
                        else -> "Отслеживать время в ней?"
                    }
                    Text(hint, style = MaterialTheme.typography.bodySmall)
                }
                IconButton(onClick = { vm.markAppsSeen(pending) }) { Icon(AppIcons.Close, "Скрыть все") }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val primary = if (app.isManga) AppAssignment.Category(AppCategory.MANGA) else AppAssignment.Game
                Button(onClick = { vm.assignApp(app, primary) }) { Text(assignmentLabel(primary, habits)) }
                Box {
                    OutlinedButton(onClick = { menu = true }) { Text("Другое…") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        buildList {
                            add(AppAssignment.Game)
                            add(AppAssignment.Category(AppCategory.MANGA))
                            add(AppAssignment.Category(AppCategory.READER))
                            add(AppAssignment.Category(AppCategory.OTHER))
                            habits.forEach { add(AppAssignment.Habit(it.id)) }
                        }.forEach { o ->
                            DropdownMenuItem(text = { Text(assignmentLabel(o, habits)) }, onClick = { menu = false; vm.assignApp(app, o) })
                        }
                    }
                }
                TextButton(onClick = { vm.markAppsSeen(listOf(app)) }) { Text("Не отслеживать") }
            }
        }
    }
}
