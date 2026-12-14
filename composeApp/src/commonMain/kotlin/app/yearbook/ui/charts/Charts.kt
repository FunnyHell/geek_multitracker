package app.yearbook.ui.charts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yearbook.analytics.Ranked
import app.yearbook.core.Calendar
import app.yearbook.ui.Fmt
import kotlin.math.max
import kotlin.math.sqrt

/** Что считается новой картиной для графиков: период показанных данных. */
val LocalRevealKey = androidx.compose.runtime.compositionLocalOf<Any?> { null }

/** Анимация появления 0→1 при открытии и смене периода. Автообновление тех же данных её не повторяет. */
@Composable
fun rememberReveal(durationMs: Int = 700): Float {
    val key = LocalRevealKey.current
    val a = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { a.animateTo(1f, tween(durationMs, easing = FastOutSlowInEasing)) }
    return a.value
}

/**
 * Наведение мышью (ПК) и тап (телефон) по графику: [onHover] получает позицию курсора или null,
 * тап закрепляет/снимает выбор через [onTap].
 */
fun Modifier.hoverTap(key: Any?, onHover: (Offset?) -> Unit, onTap: (Offset) -> Unit): Modifier = pointerInput(key) {
    awaitPointerEventScope {
        while (true) {
            val e = awaitPointerEvent()
            val pos = e.changes.firstOrNull()?.position ?: continue
            when (e.type) {
                PointerEventType.Move, PointerEventType.Enter -> onHover(pos)
                PointerEventType.Exit -> onHover(null)
                PointerEventType.Press -> onTap(pos)
                else -> Unit
            }
        }
    }
}

/** Выбор элемента графика: наведённый важнее закреплённого тапом. */
@Composable
fun <T> rememberChartSelection(key: Any?): ChartSelection<T> = remember(key) { ChartSelection() }

class ChartSelection<T> {
    var hovered by mutableStateOf<T?>(null)
    var pinned by mutableStateOf<T?>(null)
    val selected: T? get() = hovered ?: pinned
    fun tap(v: T?) { pinned = if (v == pinned) null else v }
}

/** Строка легенды «■ название ··· значение». */
/** Заливка: сплошная или, если есть [hatch], в косую полоску из двух цветов. */
fun Density.fill(color: Color, hatch: Color?): Brush = if (hatch == null) SolidColor(color) else Brush.linearGradient(
    0f to color, 0.6f to color, 0.6f to hatch, 1f to hatch,
    start = Offset.Zero, end = Offset(4.dp.toPx(), 4.dp.toPx()), tileMode = TileMode.Repeated,
)

@Composable
fun LegendRow(color: Color, name: String, value: String, hatch: Color? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(LocalDensity.current.fill(color, hatch)))
        Spacer(Modifier.width(8.dp))
        Text(name, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** [hatch] — второй цвет, если сегмент в полоску. */
data class BarSegment(val color: Color, val value: Float, val name: String = "", val hatch: Color? = null)
/** [title] — полная подпись для подсказки (например «Июль 2026»), [label] — короткая под столбцом. */
data class StackedBar(val label: String, val segments: List<BarSegment>, val title: String = label)

/**
 * Столбцы с накоплением (время по месяцам × категории). С [format] интерактивны:
 * наведение или тап по столбцу показывает под графиком итог и разбивку по сегментам.
 */
@Composable
fun StackedBarChart(bars: List<StackedBar>, modifier: Modifier = Modifier, height: Int = 180, format: ((Float) -> String)? = null) {
    val reveal = rememberReveal()
    val measurer = rememberTextMeasurer()
    val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
    val grid = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    val sel = rememberChartSelection<Int>(bars)
    var width by remember { mutableStateOf(0f) }
    fun barAt(p: Offset): Int? = if (bars.isEmpty() || width <= 0f) null else (p.x / (width / bars.size)).toInt().takeIf { it in bars.indices }
    Column(modifier.fillMaxWidth()) {
    Canvas(
        Modifier.fillMaxWidth().height(height.dp).then(
            if (format == null) Modifier else Modifier.hoverTap(bars, { p -> sel.hovered = p?.let(::barAt) }, { p -> sel.tap(barAt(p)) }),
        ),
    ) {
        width = size.width
        if (bars.isEmpty()) return@Canvas
        val selected = sel.selected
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
            val dim = selected != null && selected != i
            bar.segments.forEach { s ->
                val h = chartH * (s.value / maxValue) * reveal
                if (h > 0.5f) drawRoundRect(fill(s.color, s.hatch), Offset(x, top - h), Size(barW, h), CornerRadius(3.dp.toPx()), alpha = if (dim) 0.35f else 1f)
                top -= h
            }
            if (bars.size <= 14 || i % 2 == 0) {
                val layout = measurer.measure(bar.label, style)
                drawText(layout, topLeft = Offset(i * slot + (slot - layout.size.width) / 2, chartH + 3.dp.toPx()))
            }
        }
    }
    if (format != null) {
        val i = sel.selected
        if (i == null) {
            Text("Наведите или нажмите на столбец", style = MaterialTheme.typography.bodySmall, color = labelColor)
        } else {
            val bar = bars[i]
            val total = bar.segments.sumOf { it.value.toDouble() }.toFloat()
            Text("${bar.title} · ${if (total > 0f) format(total) else "ничего не отмечено"}", style = MaterialTheme.typography.labelLarge)
            if (bar.segments.size > 1 || bar.segments.firstOrNull()?.name?.isNotEmpty() == true) {
                bar.segments.filter { it.value > 0f }.sortedByDescending { it.value }.forEach { LegendRow(it.color, it.name, format(it.value), it.hatch) }
            }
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
    /** Сколько недель в периоде: значения в подсказке делятся на это число («в среднем за неделю»). */
    weeks: Double = 1.0,
) {
    val avg = { ms: Long -> if (weeks <= 1.0) ms else (ms / weeks).toLong() }
    val reveal = rememberReveal()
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
                Text(
                    if (weeks > 1.0) "Средняя неделя за ${weeks.toInt()} нед. Наведите или нажмите на клетку — покажу, из чего сложился час"
                    else "Наведите или нажмите на клетку — покажу, из чего сложился час",
                    style = MaterialTheme.typography.bodySmall, color = labelColor,
                )
            } else {
                val (d, h) = sel
                val parts = breakdown.mapNotNull { (cat, g) -> g[d][h].takeIf { it > 0 }?.let { cat to it } }.sortedByDescending { it.second }
                Text(
                    "${Fmt.weekdays[d].replaceFirstChar { it.uppercase() }}, $h:00–${h + 1}:00 · " +
                        if (weeks > 1.0) "в среднем ${Fmt.hours(avg(grid[d][h]))} в неделю (всего ${Fmt.hours(grid[d][h])})"
                        else "всего ${Fmt.hours(grid[d][h])}",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (parts.isEmpty()) Text("Ничего не отмечено", style = MaterialTheme.typography.bodySmall, color = labelColor)
                parts.forEach { (cat, ms) -> LegendRow(CategoryColors.of(cat), Fmt.category(cat), Fmt.hours(avg(ms))) }
            }
        }
    }
}

/** [detail] — значение для подсказки при наведении (например «12 ч 30 мин»). */
data class Slice(val label: String, val color: Color, val value: Float, val detail: String = "", val hatch: Color? = null)

/** Кольцевая диаграмма долей с легендой. */
@Composable
fun DonutChart(slices: List<Slice>, center: String, caption: String, modifier: Modifier = Modifier) {
    val reveal = rememberReveal(900)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    val sel = rememberChartSelection<Int>(slices)
    var side by remember { mutableStateOf(0f) }
    fun sliceAt(p: Offset): Int? {
        val total = slices.sumOf { it.value.toDouble() }.takeIf { it > 0 } ?: return null
        val c = side / 2
        val dx = p.x - c; val dy = p.y - c
        val r = sqrt(dx * dx + dy * dy)
        if (r < c * 0.55f || r > c) return null
        var deg = (kotlin.math.atan2(dy, dx) * 180.0 / kotlin.math.PI + 90.0)
        if (deg < 0) deg += 360.0
        var acc = 0.0
        slices.forEachIndexed { i, s -> acc += 360.0 * s.value / total; if (deg <= acc) return i }
        return null
    }
    val selected = sel.selected
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(150.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(150.dp).hoverTap(slices, { p -> sel.hovered = p?.let(::sliceAt) }, { p -> sel.tap(sliceAt(p)) })) {
                side = size.width
                val stroke = 22.dp.toPx()
                val inset = stroke / 2
                val arcSize = Size(size.width - stroke, size.height - stroke)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
                val total = slices.sumOf { it.value.toDouble() }.toFloat().takeIf { it > 0 } ?: return@Canvas
                var start = -90f
                for (s in slices) {
                    val sweep = 360f * s.value / total * reveal
                    val i = slices.indexOf(s)
                    val w = if (selected == i) stroke * 1.15f else stroke
                    if (sweep > 0.5f) drawArc(
                        fill(s.color, s.hatch), start, sweep - 1.2f, false, Offset(inset, inset), arcSize,
                        alpha = if (selected != null && selected != i) 0.35f else 1f, style = Stroke(w, cap = StrokeCap.Butt),
                    )
                    start += sweep
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 26.dp)) {
                val s = selected?.let { slices.getOrNull(it) }
                Text(s?.detail?.ifEmpty { null } ?: center, style = if (s != null) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Text(s?.label ?: caption, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(16.dp))
        val total = slices.sumOf { it.value.toDouble() }.coerceAtLeast(1e-9)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            slices.take(7).forEachIndexed { i, s ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.hoverTap(slices, { p -> sel.hovered = if (p != null) i else null }, { sel.tap(i) })) {
                    Canvas(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp))) { drawRect(fill(s.color, s.hatch)) }
                    Spacer(Modifier.width(8.dp))
                    Text("${s.label} · ${Fmt.percent(s.value.toLong(), total.toLong())}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** График-область по дням (активность за период). */
@Composable
fun AreaChart(values: List<Float>, color: Color, modifier: Modifier = Modifier, height: Int = 120, pointLabel: ((Int) -> String)? = null) {
    val reveal = rememberReveal()
    val sel = rememberChartSelection<Int>(values)
    var width by remember { mutableStateOf(0f) }
    fun indexAt(p: Offset): Int? = if (values.size < 2 || width <= 0f) null else (p.x / (width / (values.size - 1)) + 0.5f).toInt().coerceIn(values.indices)
    val marker = MaterialTheme.colorScheme.onSurface
    Column(modifier.fillMaxWidth()) {
    Canvas(
        Modifier.fillMaxWidth().height(height.dp).then(
            if (pointLabel == null) Modifier else Modifier.hoverTap(values, { p -> sel.hovered = p?.let(::indexAt) }, { p -> sel.tap(indexAt(p)) }),
        ),
    ) {
        width = size.width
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
        sel.selected?.let { i ->
            val x = i * stepX
            drawLine(marker.copy(alpha = 0.4f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
            drawCircle(color, 4.dp.toPx(), Offset(x, y(values[i])))
        }
    }
    if (pointLabel != null) {
        val i = sel.selected
        Text(
            if (i == null) "Наведите или нажмите на график" else pointLabel(i),
            style = if (i == null) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge,
            color = if (i == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
    }
}

/** Календарная сетка в стиле GitHub: колонки — недели, строки — дни недели. */
@Composable
fun CalendarGrid(
    days: Map<Long, Long>, fromEpochDay: Long, toEpochDay: Long, color: Color, modifier: Modifier = Modifier,
    dayLabel: ((epochDay: Long, ms: Long) -> String)? = null,
) {
    val empty = MaterialTheme.colorScheme.surfaceContainerHigh
    val outline = MaterialTheme.colorScheme.onSurface
    val start = fromEpochDay - Calendar.fromEpochDay(fromEpochDay).dayOfWeek
    val weeks = ((toEpochDay - start) / 7 + 1).toInt()
    val sel = rememberChartSelection<Long>(days)
    var width by remember { mutableStateOf(0f) }
    fun dayAt(p: Offset): Long? {
        val cell = width / weeks
        if (cell <= 0f) return null
        val w = (p.x / cell).toInt(); val d = (p.y / cell).toInt()
        val day = start + w * 7 + d
        return day.takeIf { w in 0 until weeks && d in 0..6 && it in fromEpochDay..toEpochDay }
    }
    Column(modifier.fillMaxWidth()) {
    Canvas(
        Modifier.fillMaxWidth().aspectRatio(weeks / 7f).then(
            if (dayLabel == null) Modifier else Modifier.hoverTap(days, { p -> sel.hovered = p?.let(::dayAt) }, { p -> sel.tap(dayAt(p)) }),
        ),
    ) {
        width = size.width
        val cell = size.width / weeks
        val gap = cell * 0.15f
        val maxV = max(days.values.maxOrNull() ?: 1L, 1L).toFloat()
        for (w in 0 until weeks) for (d in 0 until 7) {
            val day = start + w * 7 + d
            if (day < fromEpochDay || day > toEpochDay) continue
            val v = (days[day] ?: 0L) / maxV
            val c = if (v <= 0f) empty else color.copy(alpha = 0.25f + 0.75f * v)
            drawRoundRect(c, Offset(w * cell + gap / 2, d * cell + gap / 2), Size(cell - gap, cell - gap), CornerRadius(cell * 0.2f))
            if (sel.selected == day) drawRoundRect(outline, Offset(w * cell + gap / 2, d * cell + gap / 2), Size(cell - gap, cell - gap), CornerRadius(cell * 0.2f), style = Stroke(1.5.dp.toPx()))
        }
    }
    if (dayLabel != null) {
        val day = sel.selected
        Text(
            if (day == null) "Наведите или нажмите на день" else dayLabel(day, days[day] ?: 0L),
            style = if (day == null) MaterialTheme.typography.bodySmall else MaterialTheme.typography.labelLarge,
            color = if (day == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
    }
}

/** Рейтинг с горизонтальными полосами. */
@Composable
fun RankList(
    items: List<Ranked>, color: Color, modifier: Modifier = Modifier,
    /** Нажатие на строку — открыть страницу (игры, тайтла, артиста…); null — строки не кликабельны. */
    onOpen: ((Ranked) -> Unit)? = null,
    valueText: (Ranked) -> String = { Fmt.hours(it.valueMs) },
) {
    val reveal = rememberReveal()
    val maxV = max(items.maxOfOrNull { it.valueMs } ?: 1L, 1L).toFloat()
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items.forEachIndexed { i, r ->
            Column(if (onOpen != null) Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen(r) } else Modifier) {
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
