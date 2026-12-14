package app.yearbook.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.ActivityData
import app.yearbook.analytics.ActivityFilter
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.StatsCalculator
import app.yearbook.analytics.narrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Значение фильтра: что подставить и как назвать. */
data class FilterOption<T>(val value: T, val label: String)

/**
 * Общая строка фильтров разделов. Каждый фильтр — чип: короткий набор показывается чипами целиком, длинный (жанры)
 * открывается списком. «Все» — снятый фильтр.
 */
@Composable
fun FilterRow(modifier: Modifier = Modifier, content: @Composable () -> Unit) =
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) { content() }

/** Выбор из длинного списка: «Жанр» → «Жанр: рок». */
@Composable
fun <T> FilterMenu(name: String, options: List<FilterOption<T>>, selected: T?, onSelect: (T?) -> Unit) {
    if (options.isEmpty() && selected == null) return
    var open by remember { mutableStateOf(false) }
    Box {
        val label = selected?.let { s -> options.firstOrNull { it.value == s }?.label ?: s.toString() }
        FilterChip(selected = selected != null, onClick = { open = true }, label = { Text(if (label == null) "$name ▾" else "$name: $label ▾") })
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.heightIn(max = 420.dp)) {
            DropdownMenuItem(text = { Text("Все") }, onClick = { onSelect(null); open = false })
            options.forEach { o -> DropdownMenuItem(text = { Text(o.label) }, onClick = { onSelect(o.value); open = false }) }
        }
    }
}

/** Короткий набор взаимоисключающих значений; повторное нажатие снимает. Одно значение — выбирать не из чего, чипов нет. */
@Composable
fun <T> FilterChips(options: List<FilterOption<T>>, selected: T?, onSelect: (T?) -> Unit) {
    if (options.size < 2 && selected == null) return
    options.forEach { o -> FilterChip(selected = o.value == selected, onClick = { onSelect(if (o.value == selected) null else o.value) }, label = { Text(o.label) }) }
}

/** Данные периода, суженные фильтром, и посчитанная по ним статистика. */
class Narrowed(val filter: ActivityFilter, val data: ActivityData, val stats: PeriodStats)

/** Пересчитать статистику под фильтр в фоне. Пустой фильтр возвращает уже посчитанное, без работы. */
@Composable
fun rememberNarrowed(vm: AppViewModel, filter: ActivityFilter): State<Narrowed?> {
    val dashboard by vm.dashboard.collectAsState()
    return produceState(dashboard?.takeIf { filter.isEmpty }?.let { Narrowed(filter, it.data, it.stats) }, dashboard, filter) {
        val d = dashboard ?: run { value = null; return@produceState }
        value = if (filter.isEmpty) Narrowed(filter, d.data, d.stats)
        else withContext(Dispatchers.Default) { d.data.narrow(filter).let { Narrowed(filter, it, StatsCalculator.compute(it)) } }
    }
}

fun musicSources(data: ActivityData?): List<FilterOption<String>> {
    val services = data?.plays?.mapTo(HashSet()) { it.service }.orEmpty() + (if (data?.videos?.any { it.source == "YTM" } == true) setOf("YTM") else emptySet())
    return listOf(FilterOption("SPOTIFY", "Spotify"), FilterOption("YTM", "YouTube Music")).filter { it.value in services }
}

fun gameSources(data: ActivityData?): List<FilterOption<String>> =
    data?.games?.mapTo(LinkedHashSet()) { it.source.name }.orEmpty().sorted().map { FilterOption(it, gameSourceName(it)) }

fun gameSourceName(s: String) = when (s) {
    "PROCESS" -> "Процесс на ПК"
    "STEAM_PRESENCE" -> "Статус Steam"
    "ANDROID_USAGE" -> "Android"
    else -> s
}
