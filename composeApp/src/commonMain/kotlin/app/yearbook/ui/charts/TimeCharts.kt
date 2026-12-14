package app.yearbook.ui.charts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.TimeState
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.Fmt
import app.yearbook.ui.theme.CategoryColors

/** Занятие в реальном времени: сколько всего и сколько из этого под музыку (бывает только у игр). */
private data class Occupation(val category: ActivityCategory, val ms: Long, val withMusic: Long)

private fun occupations(byState: Map<TimeState, Long>): List<Occupation> = byState.filterValues { it > 0 }.toList().groupBy { it.first.main }
    .map { (c, l) -> Occupation(c, l.sumOf { it.second }, l.filter { it.first.withMusic }.sumOf { it.second }) }.sortedByDescending { it.ms }

/** Куски для графиков: от самого долгого занятия, игры с музыкой — сразу за играми. */
fun statesByTime(byState: Map<TimeState, Long>): List<Pair<TimeState, Long>> =
    occupations(byState).flatMap { o -> listOf(TimeState(o.category) to o.ms - o.withMusic, TimeState(o.category, true) to o.withMusic) }.filter { it.second > 0 }

/** Полоса реального времени по занятиям и подписи к ней: ширины кусков в сумме — всё время. */
@Composable
fun StateStrip(byState: Map<TimeState, Long>, modifier: Modifier = Modifier) {
    val states = statesByTime(byState)
    val total = states.sumOf { it.second }.takeIf { it > 0 } ?: return
    val density = LocalDensity.current
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            states.forEach { (s, ms) ->
                val share = ms.toFloat() / total
                // Доли меньше половины процента на полосе не видны; в подписях они есть.
                if (share >= 0.005f) Box(Modifier.weight(share).fillMaxHeight().background(density.fill(CategoryColors.of(s.main), CategoryColors.hatch(s))))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            occupations(byState).forEach { o ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(CategoryColors.of(o.category)))
                    Text(Fmt.category(o.category), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Fmt.hours(o.ms), style = MaterialTheme.typography.labelLarge)
                    if (o.withMusic > 0) WithMusic(o)
                }
            }
        }
    }
}

/** Пояснение к штриховке: «▨ с музыкой 3 ч». */
@Composable
private fun WithMusic(o: Occupation) = Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
    val state = TimeState(o.category, true)
    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(LocalDensity.current.fill(CategoryColors.of(o.category), CategoryColors.hatch(state))))
    Text("с музыкой ${Fmt.hours(o.withMusic)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Круг «куда ушло время»: доли реального времени, без удвоения. */
@Composable
fun TimeDonut(stats: PeriodStats) = DonutChart(
    statesByTime(stats.byState).map { (s, ms) -> Slice(Fmt.state(s), CategoryColors.of(s.main), ms.toFloat(), Fmt.hours(ms), CategoryColors.hatch(s)) },
    Fmt.hoursShort(stats.totalTrackedMs), "всего",
)

/** То же полосами: доля каждого занятия в реальном времени, штриховка — игры с музыкой. */
@Composable
fun OccupationBars(stats: PeriodStats) {
    val total = stats.totalTrackedMs.coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    val density = LocalDensity.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        occupations(stats.byState).forEach { o ->
            val color = CategoryColors.of(o.category)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(Fmt.category(o.category), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${Fmt.hours(o.ms)} · ${Fmt.percent(o.ms, total)}", style = MaterialTheme.typography.labelLarge)
                }
                Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(track)) {
                    (o.ms - o.withMusic).takeIf { it > 0 }?.let { Box(Modifier.weight(it.toFloat()).fillMaxHeight().background(color)) }
                    if (o.withMusic > 0) Box(Modifier.weight(o.withMusic.toFloat()).fillMaxHeight().background(density.fill(color, CategoryColors.hatch(TimeState(o.category, true)))))
                    (total - o.ms).takeIf { it > 0 }?.let { Box(Modifier.weight(it.toFloat())) }
                }
                if (o.withMusic > 0) WithMusic(o)
            }
        }
    }
}
