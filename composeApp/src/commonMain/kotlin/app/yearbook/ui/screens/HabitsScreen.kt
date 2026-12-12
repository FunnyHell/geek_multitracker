package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.adaptive.layout.AnimatedPane
import androidx.compose.material3.adaptive.layout.ListDetailPaneScaffoldRole
import app.yearbook.ui.AdaptiveListDetail
import androidx.compose.material3.adaptive.navigation.rememberListDetailPaneScaffoldNavigator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.domain.HabitCategory
import app.yearbook.domain.HabitUnit
import app.yearbook.habits.RunningTimer
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.HabitItem
import app.yearbook.ui.SectionCard
import app.yearbook.ui.charts.CalendarGrid
import app.yearbook.ui.theme.NumberStyle
import kotlinx.coroutines.launch

private val Palette = listOf(0xFF6C8EF5, 0xFF3DDC97, 0xFFFF7AA8, 0xFFFFC857, 0xFF4CC9F0, 0xFFFF8C42, 0xFF9EE493, 0xFFC79BFF)

@Composable
fun HabitsScreen(vm: AppViewModel) {
    val habits by vm.habits.collectAsState()
    val timers by vm.timers.collectAsState()
    val now by vm.now.collectAsState()
    val navigator = rememberListDetailPaneScaffoldNavigator<String>()
    val scope = rememberCoroutineScope()
    val phone = app.yearbook.ui.LocalAppActions.current?.openSettings != null
    var creating by remember { mutableStateOf(false) }

    AdaptiveListDetail(
        navigator = navigator,
        listPane = {
            AnimatedPane {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    floatingActionButton = {
                        ExtendedFloatingActionButton(
                            onClick = { creating = true },
                            icon = { Icon(AppIcons.Add, null) },
                            text = { Text("Привычка") },
                        )
                    },
                ) { padding ->
                    LazyColumn(
                        Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (phone) item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("Привычки", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(start = 4.dp))
                                app.yearbook.ui.TopActions()
                            }
                        }
                        items(timers, key = { "t-" + it.sessionId }) { t -> RunningTimerCard(t, now) { vm.stopTimer(t.sessionId) } }
                        if (habits.isEmpty()) item { EmptyHint("Создайте первую привычку: книги, учёба, тренировки или пет-проект.") }
                        items(habits, key = { it.id }) { h ->
                            val running = timers.firstOrNull { it.habitId == h.id }
                            HabitCard(
                                h, running != null,
                                onToggle = { if (running != null) vm.stopTimer(running.sessionId) else vm.startTimer(h.id) },
                                onOpen = { scope.launch { navigator.navigateTo(ListDetailPaneScaffoldRole.Detail, h.id) } },
                            )
                        }
                    }
                }
            }
        },
        detailPane = {
            AnimatedPane {
                val id = navigator.currentDestination?.contentKey
                val habit = habits.firstOrNull { it.id == id }
                if (habit == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { EmptyHint("Выберите привычку") }
                } else {
                    HabitDetail(vm, habit)
                }
            }
        },
    )
    if (creating) NewHabitDialog(onDismiss = { creating = false }) { name, cat, unit, color, target ->
        vm.createHabit(name, cat, unit, color, target)
        creating = false
    }
}

@Composable
private fun RunningTimerCard(t: RunningTimer, now: Long, onStop: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color(t.colorArgb).copy(alpha = 0.18f))) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.habitName, style = MaterialTheme.typography.titleMedium)
                Text(Fmt.clock(now - t.startedAt), style = NumberStyle.copy(fontSize = NumberStyle.fontSize * 0.8f))
            }
            FilledIconButton(onClick = onStop) { Icon(AppIcons.Stop, "Остановить") }
        }
    }
}

@Composable
private fun HabitCard(h: HabitItem, running: Boolean, onToggle: () -> Unit, onOpen: () -> Unit) {
    Card(Modifier.fillMaxWidth().clickable(onClick = onOpen), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).background(Color(h.colorArgb), CircleShape))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(h.name, style = MaterialTheme.typography.titleMedium)
                Text("${Fmt.habitCategory(h.category)} · за 7 дней ${Fmt.hours(h.weekMs)}", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                h.weeklyTargetHours?.let { target ->
                    Spacer(Modifier.size(6.dp))
                    LinearProgressIndicator(
                        progress = { (h.weekMs / 3_600_000.0 / target).toFloat().coerceIn(0f, 1f) },
                        color = Color(h.colorArgb), modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            FilledIconButton(onClick = onToggle) { Icon(if (running) AppIcons.Stop else AppIcons.Play, if (running) "Стоп" else "Старт") }
        }
    }
}

@Composable
private fun HabitDetail(vm: AppViewModel, h: HabitItem) {
    val dashboard by vm.dashboard.collectAsState()
    var manual by remember { mutableStateOf(false) }
    val period = dashboard?.choice?.period
    val streak = dashboard?.stats?.streaks?.firstOrNull { it.habitId == h.id }
    val days = remember(dashboard, h.id) { vm.habitDays(h.id) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(h.name, style = MaterialTheme.typography.headlineMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column { Text("${streak?.currentDays ?: 0}", style = NumberStyle); Text("дней подряд сейчас", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Column { Text("${streak?.longestDays ?: 0}", style = NumberStyle); Text("лучшая серия", color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        if (period != null) {
            SectionCard("Календарь · ${dashboard?.choice?.label()}") {
                CalendarGrid(days, period.startDate.epochDay, period.endDateExclusive.epochDay - 1, Color(h.colorArgb), dayLabel = { day, ms ->
                    "${Fmt.date(app.yearbook.core.Calendar.fromEpochDay(day))} · ${if (ms > 0) Fmt.hours(ms) else "не отмечено"}"
                })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { manual = true }) { Text("Добавить задним числом") }
            TextButton(onClick = { vm.archiveHabit(h.id) }) { Text("В архив") }
        }
    }
    if (manual) ManualEntryDialog(vm, h, onDismiss = { manual = false })
}

@Composable
private fun NewHabitDialog(onDismiss: () -> Unit, onCreate: (String, HabitCategory, HabitUnit, Long, Double?) -> Unit) {
    var name by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(HabitCategory.BOOK) }
    var unit by remember { mutableStateOf(HabitUnit.TIME) }
    var color by remember { mutableStateOf(Palette.first()) }
    var target by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Новая привычка") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text("Название") }, singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HabitCategory.entries.forEach { c -> FilterChip(c == category, { category = c }, label = { Text(Fmt.habitCategory(c)) }) }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(HabitUnit.TIME to "Время", HabitUnit.PAGES to "Страницы", HabitUnit.COUNT to "Количество").forEach { (u, t) ->
                        FilterChip(u == unit, { unit = u }, label = { Text(t) })
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Palette.forEach { c ->
                        Box(
                            Modifier.size(if (c == color) 32.dp else 26.dp).background(Color(c), CircleShape).clickable { color = c },
                        )
                    }
                }
                OutlinedTextField(target, { target = it.filter { ch -> ch.isDigit() || ch == ',' || ch == '.' } },
                    label = { Text("Цель, часов в неделю (необязательно)") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = {
                onCreate(name, category, unit, color, target.replace(',', '.').toDoubleOrNull())
            }) { Text("Создать") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

/** Ручной ввод: дата и время начала в местном времени устройства, длительность в минутах. */
@Composable
private fun ManualEntryDialog(vm: AppViewModel, h: HabitItem, onDismiss: () -> Unit) {
    val offset = vm.graph.clock.utcOffsetMinutes(vm.graph.clock.nowMs())
    val today = Calendar.localDate(vm.graph.clock.nowMs(), offset)
    var date by remember { mutableStateOf(today.toString()) }
    var start by remember { mutableStateOf("19:00") }
    var minutes by remember { mutableStateOf("30") }
    var quantity by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var tags by remember { mutableStateOf("") }
    val parsed = runCatching {
        val d = CivilDate.parse(date)
        val (hh, mm) = start.split(":").map { it.trim().toInt() }
        require(hh in 0..23 && mm in 0..59)
        val begin = Calendar.startOfDayUtc(d, offset) + hh * Calendar.HOUR_MS + mm * Calendar.MINUTE_MS
        begin to begin + minutes.toLong() * Calendar.MINUTE_MS
    }.getOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${h.name}: запись задним числом") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(date, { date = it }, label = { Text("Дата (ГГГГ-ММ-ДД)") }, singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(start, { start = it }, label = { Text("Начало") }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(minutes, { minutes = it.filter(Char::isDigit) }, label = { Text("Минут") }, singleLine = true, modifier = Modifier.weight(1f))
                }
                if (h.unit != HabitUnit.TIME) {
                    OutlinedTextField(quantity, { quantity = it }, label = { Text(if (h.unit == HabitUnit.PAGES) "Страниц" else "Количество") }, singleLine = true)
                }
                OutlinedTextField(note, { note = it }, label = { Text("Заметка") })
                OutlinedTextField(tags, { tags = it }, label = { Text("Теги через запятую") }, singleLine = true)
            }
        },
        confirmButton = {
            TextButton(enabled = parsed != null, onClick = {
                val (s, e) = parsed ?: return@TextButton
                vm.addManual(h.id, s, e, quantity.replace(',', '.').toDoubleOrNull(), note, tags.split(','))
                onDismiss()
            }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}
