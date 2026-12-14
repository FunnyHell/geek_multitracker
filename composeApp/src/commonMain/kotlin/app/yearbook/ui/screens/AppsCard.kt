package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.yearbook.domain.AppCategory
import app.yearbook.ui.AppAssignment
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.HabitItem
import app.yearbook.ui.InstalledApp
import app.yearbook.ui.SectionCard
import kotlinx.coroutines.launch

internal fun assignmentLabel(a: AppAssignment, habits: List<HabitItem>) = when (a) {
    AppAssignment.None -> "Не отслеживать"
    AppAssignment.Game -> "Игра"
    is AppAssignment.Category -> when (a.category) {
        AppCategory.MANGA -> "Манга"
        AppCategory.READER -> "Книги"
        else -> "Приложение"
    }
    is AppAssignment.Habit -> "Привычка: " + (habits.firstOrNull { it.id == a.habitId }?.name ?: "?")
}

/**
 * Установленные приложения: сканер предлагает игры и читалки, пользователь решает, куда идёт время:
 * в «Игры», «Мангу», «Книги», просто как приложение — или в одну из привычек.
 */
@Composable
fun AppsCard(vm: AppViewModel) {
    val assignments by vm.appAssignments.collectAsState()
    val labels by vm.trackedLabels.collectAsState()
    val habits by vm.habits.collectAsState()
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var query by remember { mutableStateOf("") }
    var showAll by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun scan() = scope.launch { apps = vm.platform.installedApps() }
    LaunchedEffect(Unit) { vm.refreshTrackedApps(); if (!vm.platform.isDesktop) scan() }

    SectionCard("Приложения") {
        EmptyHint(
            if (vm.platform.isDesktop) "Время считается, пока процесс запущен, а активное — пока окно в фокусе. Игры из Steam и HoYoverse распознаются сами."
            else "Время берётся из системной статистики использования.",
        )
        if (!vm.platform.isDesktop && !vm.platform.hasUsageAccess) {
            Button(onClick = vm.platform::requestUsageAccess) { Text("Выдать доступ к статистике использования") }
        }
        val list = apps
        if (list == null) {
            Button(onClick = { scan() }) { Text("Найти установленные приложения") }
            return@SectionCard
        }
        if (list.isEmpty()) {
            EmptyHint("Ничего не нашлось.")
            OutlinedButton(onClick = { scan() }) { Text("Повторить") }
            return@SectionCard
        }
        OutlinedTextField(query, { query = it }, label = { Text("Поиск") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        val missing = assignments.keys.filter { p -> list.none { it.packageName == p } }.map { InstalledApp(it, labels[it] ?: it.removePrefix("exe:"), isGame = false) }
        val filtered = (list + missing).filter { query.isBlank() || it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true) }
        val tracked = filtered.filter { it.packageName in assignments }
        val running = filtered.filter { it.packageName !in assignments && it.running }
        val suggested = filtered.filter { it.packageName !in assignments && !it.running && (it.isGame || it.isManga) }
        val rest = filtered.filter { it.packageName !in assignments && !it.running && !it.isGame && !it.isManga }

        if (tracked.isNotEmpty()) {
            Text("Отслеживаются", style = MaterialTheme.typography.titleSmall)
            tracked.forEach { AppRow(vm, it, assignments[it.packageName] ?: AppAssignment.None, habits) }
        }
        if (running.isNotEmpty()) {
            Text("Запущены сейчас", style = MaterialTheme.typography.titleSmall)
            running.forEach { AppRow(vm, it, AppAssignment.None, habits) }
        }
        if (suggested.isNotEmpty()) {
            Text("Похоже на игры и читалки", style = MaterialTheme.typography.titleSmall)
            suggested.forEach { AppRow(vm, it, AppAssignment.None, habits) }
        }
        if (rest.isNotEmpty()) {
            Text("Остальные", style = MaterialTheme.typography.titleSmall)
            val shown = if (showAll || query.isNotBlank()) rest else rest.take(15)
            shown.forEach { AppRow(vm, it, AppAssignment.None, habits) }
            if (shown.size < rest.size) TextButton(onClick = { showAll = true }) { Text("Показать все (${rest.size})") }
        }
        if (vm.platform.isDesktop) EmptyHint("Нет нужной программы? Запустите её и обновите список — она появится в «Запущены сейчас».")
        OutlinedButton(onClick = { scan() }) { Text("Обновить список") }
        if (habits.isEmpty()) EmptyHint("Чтобы засчитывать время в привычку (например, Obsidian → «Заметки»), сначала создайте её в «Привычках».")
    }
}

@Composable
private fun AppRow(vm: AppViewModel, app: InstalledApp, current: AppAssignment, habits: List<HabitItem>) {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(app.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            val hint = listOfNotNull(
                app.detail ?: app.packageName.removePrefix("exe:"),
                "похоже на игру".takeIf { app.isGame && current == AppAssignment.None },
                "похоже на читалку манги".takeIf { app.isManga && current == AppAssignment.None },
            ).joinToString(" · ")
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
        Box {
            val text = assignmentLabel(current, habits)
            if (current == AppAssignment.None) OutlinedButton(onClick = { open = true }) { Text("Отслеживать…") }
            else Button(onClick = { open = true }) { Text(text, maxLines = 1) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                val options = buildList {
                    add(AppAssignment.Game)
                    add(AppAssignment.Category(AppCategory.MANGA))
                    add(AppAssignment.Category(AppCategory.READER))
                    add(AppAssignment.Category(AppCategory.OTHER))
                    habits.forEach { add(AppAssignment.Habit(it.id)) }
                    if (current != AppAssignment.None) add(AppAssignment.None)
                }
                options.forEach { o ->
                    DropdownMenuItem(text = { Text(assignmentLabel(o, habits)) }, onClick = { open = false; vm.assignApp(app, o) })
                }
            }
        }
    }
    HorizontalDivider()
}
