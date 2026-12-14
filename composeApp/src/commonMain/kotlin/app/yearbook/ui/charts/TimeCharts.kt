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
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.TimeSplit
import app.yearbook.analytics.TimeState
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.Fmt
import app.yearbook.ui.theme.CategoryColors

/** Полоса реального времени по состояниям и подписи к ней: ширины кусков в сумме — всё время. */
@Composable
fun StateStrip(byState: Map<TimeState, Long>, modifier: Modifier = Modifier) {
    val states = byState.filterValues { it > 0 }.toList().sortedWith(compareBy(TimeSplit.order) { it.first })
    val total = states.sumOf { it.second }.takeIf { it > 0 } ?: return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp)), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            states.forEach { (s, ms) ->
                val share = ms.toFloat() / total
                // Доли меньше половины процента на полосе не видны; в подписях они есть.
                if (share >= 0.005f) Box(Modifier.weight(share).fillMaxHeight().background(CategoryColors.of(s)))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            states.forEach { (s, ms) ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(CategoryColors.of(s)))
                    Text(Fmt.state(s), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(Fmt.hours(ms), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * Занятия и их доля в реальном времени. Бледная часть полосы — одновременно с другим: у музыки это фон к занятиям,
 * у остальных — время под музыку. Поэтому сумма строк больше общего времени, и это не ошибка.
 */
@Composable
fun OccupationBars(stats: PeriodStats) {
    val total = stats.totalTrackedMs.coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainerHighest
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        stats.totalsByCategory.filterValues { it > 0 }.toList().sortedByDescending { it.second }.forEach { (c, ms) ->
            val together = if (c == ActivityCategory.MUSIC) stats.byState.filterKeys { it.withMusic }.values.sum() else stats.byState[TimeState(c, true)] ?: 0L
            val alone = (ms - together).coerceAtLeast(0)
            val color = CategoryColors.of(c)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Text(Fmt.category(c), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text("${Fmt.hours(ms)} · ${Fmt.percent(ms, total)}", style = MaterialTheme.typography.labelLarge)
                }
                Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(track)) {
                    if (alone > 0) Box(Modifier.weight(alone.toFloat()).fillMaxHeight().background(color))
                    if (together > 0) Box(Modifier.weight(together.toFloat()).fillMaxHeight().background(color.copy(alpha = 0.45f)))
                    (total - ms).takeIf { it > 0 }?.let { Box(Modifier.weight(it.toFloat())) }
                }
                if (together > 0) Text(
                    (if (c == ActivityCategory.MUSIC) "фоном " else "под музыку ") + Fmt.hours(together),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
