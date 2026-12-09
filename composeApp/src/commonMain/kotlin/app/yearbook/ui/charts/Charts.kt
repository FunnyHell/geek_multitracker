package app.yearbook.ui.charts

import androidx.compose.foundation.background
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import app.yearbook.domain.ActivityCategory
import app.yearbook.ui.theme.CategoryColors
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yearbook.analytics.Ranked
import app.yearbook.core.Calendar
import app.yearbook.ui.Fmt
import kotlin.math.max
import kotlin.math.sqrt

/** Анимация появления 0→1 при смене данных [key]. */
@Composable
fun rememberReveal(key: Any?, durationMs: Int = 700): Float {
    val a = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { a.animateTo(1f, tween(durationMs, easing = FastOutSlowInEasing)) }
    return a.value
}

data class BarSegment(val color: Color, val value: Float)
data class StackedBar(val label: String, val segments: List<BarSegment>)

/** Столбцы с накоплением (время по месяцам × категории). */
@Composable
fun StackedBarChart(bars: List<StackedBar>, modifier: Modifier = Modifier, height: Int = 180) {
    val reveal = rememberReveal(bars)
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    Canvas(modifier.fillMaxWidth().height(height.dp)) {
        if (bars.isEmpty()) return@Canvas
        val labelH = 18.dp.toPx()
        val chartH = size.height - labelH
        val maxValue = max(bars.maxOf { b -> b.segments.sumOf { it.value.toDouble() }.toFloat() }, 1e-6f)
        for (i in 1..3) drawLine(grid, Offset(0f, chartH * i / 4), Offset(size.width, chartH * i / 4), 1f)
        val slot = size.width / bars.size
        val barW = slot * 0.62f
        val style = TextStyle(fontSize = 10.sp, color = labelColor)
        bars.forEachIndexed { i, bar ->
            var top = chartH
            val x = i * slot + (slot - barW) / 2
            bar.segments.forEach { s ->
                val h = chartH * (s.value / maxValue) * reveal
                if (h > 0.5f) drawRoundRect(s.color, Offset(x, top - h), Size(barW, h), CornerRadius(3.dp.toPx()))
                top -= h
            }
            if (bars.size <= 14 || i % 2 == 0) {
                val layout = measurer.measure(bar.label, style)
                drawText(layout, topLeft = Offset(i * slot + (slot - layout.size.width) / 2, chartH + 3.dp.toPx()))
            }
        }
    }
}

/** Тепловая карта «день недели × час» (местное время). */
/**
 * Тепловая карта «день недели × час». С [breakdown] интерактивна: наведение (ПК) или тап (телефон)
 * показывает под сеткой, из чего сложился этот час по категориям.
 */
@Composable
fun WeekHourHeatmap(
    grid: Array<LongArray>,
    color: Color,
    modifier: Modifier = Modifier,
    breakdown: Map<ActivityCategory, Array<LongArray>>? = null,
) {
    val reveal = rememberReveal(grid)
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val empty = MaterialTheme.colorScheme.surfaceContainerHigh
    val outline = MaterialTheme.colorScheme.onSurface
    var hovered by remember(grid) { mutableStateOf<Pair<Int, Int>?>(null) }
    var pinned by remember(grid) { mutableStateOf<Pair<Int, Int>?>(null) }
    val selected = hovered ?: pinned
    var layoutWidth by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    fun cellAt(p: Offset): Pair<Int, Int>? {
        val labelW = with(density) { 22.dp.toPx() }
        val cell = (layoutWidth - labelW) / 24f
        if (cell <= 0f || p.x < labelW) return null
        val h = ((p.x - labelW) / cell).toInt()
        val d = (p.y / cell).toInt()
        return if (h in 0..23 && d in 0..6) d to h else null
    }
    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier.fillMaxWidth().aspectRatio(24f / 8.6f).then(
                if (breakdown == null) Modifier else Modifier.pointerInput(grid) {
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            val pos = e.changes.firstOrNull()?.position ?: continue
                            when (e.type) {
                                PointerEventType.Move -> hovered = cellAt(pos)
                                PointerEventType.Exit -> hovered = null
                                PointerEventType.Press -> { val c = cellAt(pos); pinned = if (c == pinned) null else c }
                                else -> Unit
                            }
                        }
                    }
                },
            ),
        ) {
            layoutWidth = size.width
            val labelW = 22.dp.toPx()
            val cell = (size.width - labelW) / 24f
            val gap = cell * 0.12f
            val maxV = max(grid.maxOf { row -> row.max() }, 1L).toFloat()
            val style = TextStyle(fontSize = 9.sp, color = labelColor)
            for (d in 0 until 7) {
                drawText(measurer.measure(Fmt.weekdaysShort[d], style), topLeft = Offset(0f, d * cell + cell * 0.15f))
                for (h in 0 until 24) {
                    val v = grid[d][h] / maxV
                    val c = if (v <= 0f) empty else color.copy(alpha = (0.15f + 0.85f * sqrt(v)) * reveal)
                    val tl = Offset(labelW + h * cell + gap / 2, d * cell + gap / 2)
                    drawRoundRect(c, tl, Size(cell - gap, cell - gap), CornerRadius(cell * 0.2f))
                    if (selected == d to h) {
                        drawRoundRect(outline, tl, Size(cell - gap, cell - gap), CornerRadius(cell * 0.2f), style = Stroke(1.5.dp.toPx()))
                    }
                }
            }
            for (h in listOf(0, 6, 12, 18)) {
                drawText(measurer.measure("$h:00", style), topLeft = Offset(labelW + h * cell, 7 * cell + 1.dp.toPx()))
            }
        }
        if (breakdown != null) {
            val sel = selected
            if (sel == null) {
                Text("Наведите или нажмите на клетку — покажу, из чего сложился час", style = MaterialTheme.typography.bodySmall, color = labelColor)
            } else {
                val (d, h) = sel
                val parts = breakdown.mapNotNull { (cat, g) -> g[d][h].takeIf { it > 0 }?.let { cat to it } }.sortedByDescending { it.second }
                Text(
                    "${Fmt.weekdays[d].replaceFirstChar { it.uppercase() }}, $h:00–${h + 1}:00 · всего ${Fmt.hours(grid[d][h])} за период",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (parts.isEmpty()) Text("Ничего не отмечено", style = MaterialTheme.typography.bodySmall, color = labelColor)
                parts.forEach { (cat, ms) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(CategoryColors.of(cat)))
                        Spacer(Modifier.width(8.dp))
                        Text(Fmt.category(cat), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                        Text(Fmt.hours(ms), style = MaterialTheme.typography.bodySmall, color = labelColor)
                    }
                }
            }
        }
    }
}

data class Slice(val label: String, val color: Color, val value: Float)

/** Кольцевая диаграмма долей с легендой. */
@Composable
fun DonutChart(slices: List<Slice>, center: String, caption: String, modifier: Modifier = Modifier) {
    val reveal = rememberReveal(slices, 900)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(150.dp)) {
                val stroke = 22.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                val total = slices.sumOf { it.value.toDouble() }.toFloat().takeIf { it > 0 } ?: return@Canvas
                var start = -90f
                for (s in slices) {
                    val sweep = 360f * s.value / total * reveal
                    if (sweep > 0.5f) drawArc(s.color, start, sweep - 1.2f, false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
                    start += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(center, style = MaterialTheme.typography.titleLarge)
                Text(caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(16.dp))
        val total = slices.sumOf { it.value.toDouble() }.coerceAtLeast(1e-9)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            slices.take(7).forEach { s ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp))) { drawRect(s.color) }
                    Spacer(Modifier.width(8.dp))
                    Text("${s.label} · ${(s.value / total * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** График-область по дням (активность за период). */
@Composable
fun AreaChart(values: List<Float>, color: Color, modifier: Modifier = Modifier, height: Int = 120) {
    val reveal = rememberReveal(values)
    Canvas(modifier.fillMaxWidth().height(height.dp)) {
        if (values.size < 2) return@Canvas
        val maxV = max(values.max(), 1e-6f)
        val stepX = size.width / (values.size - 1)
        fun y(v: Float) = size.height - size.height * (v / maxV) * reveal
        val line = Path().apply {
            moveTo(0f, y(values[0]))
            for (i in 1 until values.size) {
                val x0 = (i - 1) * stepX
                val x1 = i * stepX
                cubicTo(x0 + stepX / 2, y(values[i - 1]), x1 - stepX / 2, y(values[i]), x1, y(values[i]))
            }
        }
        val area = Path().apply { addPath(line); lineTo(size.width, size.height); lineTo(0f, size.height); close() }
        drawPath(area, Brush.verticalGradient(listOf(color.copy(alpha = 0.35f), color.copy(alpha = 0.02f))))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** Календарная сетка в стиле GitHub: колонки — недели, строки — дни недели. */
@Composable
fun CalendarGrid(days: Map<Long, Long>, fromEpochDay: Long, toEpochDay: Long, color: Color, modifier: Modifier = Modifier) {
    val empty = MaterialTheme.colorScheme.surfaceContainerHigh
    val start = fromEpochDay - Calendar.fromEpochDay(fromEpochDay).dayOfWeek
    val weeks = ((toEpochDay - start) / 7 + 1).toInt()
    Canvas(modifier.fillMaxWidth().aspectRatio(weeks / 7f)) {
        val cell = size.width / weeks
        val gap = cell * 0.15f
        val maxV = max(days.values.maxOrNull() ?: 1L, 1L).toFloat()
        for (w in 0 until weeks) for (d in 0 until 7) {
            val day = start + w * 7 + d
            if (day < fromEpochDay || day > toEpochDay) continue
            val v = (days[day] ?: 0L) / maxV
            val c = if (v <= 0f) empty else color.copy(alpha = 0.25f + 0.75f * v)
            drawRoundRect(c, Offset(w * cell + gap / 2, d * cell + gap / 2), Size(cell - gap, cell - gap), CornerRadius(cell * 0.2f))
        }
    }
}

/** Рейтинг с горизонтальными полосами. */
@Composable
fun RankList(items: List<Ranked>, color: Color, modifier: Modifier = Modifier, valueText: (Ranked) -> String = { Fmt.hours(it.valueMs) }) {
    val reveal = rememberReveal(items)
    val maxV = max(items.maxOfOrNull { it.valueMs } ?: 1L, 1L).toFloat()
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { i, r ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(24.dp))
                    Text(r.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(valueText(r), style = MaterialTheme.typography.labelLarge)
                }
                Spacer(Modifier.height(4.dp))
                Canvas(Modifier.fillMaxWidth().height(6.dp).padding(start = 24.dp)) {
                    drawRoundRect(track, cornerRadius = CornerRadius(size.height))
                    drawRoundRect(color, size = Size(size.width * r.valueMs / maxV * reveal, size.height), cornerRadius = CornerRadius(size.height))
                }
            }
        }
    }
}
