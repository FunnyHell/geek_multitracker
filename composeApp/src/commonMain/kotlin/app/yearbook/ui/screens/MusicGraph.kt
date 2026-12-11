package app.yearbook.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Collab
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.LocalArtist
import app.yearbook.ui.RemoteImage
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Порядок соавторов по кругу: следующий — тот, кто больше всех записывался с предыдущим,
 * чтобы дуги между соавторами были короткими и не перечёркивали граф.
 */
internal fun ringOrder(collabs: List<Collab>, links: List<Triple<String, String, Int>>): List<Collab> {
    if (collabs.size < 3 || links.isEmpty()) return collabs
    fun w(a: String, b: String) = links.firstOrNull { (x, y) -> (x == a && y == b) || (x == b && y == a) }?.third ?: 0
    val left = collabs.toMutableList()
    val out = mutableListOf(left.removeAt(0))
    while (left.isNotEmpty()) {
        val last = out.last().id
        val next = left.maxWithOrNull(compareBy<Collab> { w(last, it.id) }.thenBy { it.tracks })!!
        left.remove(next); out += next
    }
    return out
}

/**
 * Граф соавторов: исполнитель в центре, соавторы на эллипсе. Подписи — снаружи узлов, на подложке,
 * поэтому линии их не перечёркивают. Наведение выделяет связи одного соавтора.
 */
@Composable
internal fun CollabGraph(vm: AppViewModel, center: LocalArtist) {
    val ring = remember(center.id, center.collaborators, center.links) { ringOrder(center.collaborators, center.links) }
    if (ring.isEmpty()) return
    var hover by remember(center.id) { mutableStateOf<String?>(null) }
    val maxN = ring.maxOf { it.tracks }.coerceAtLeast(1)
    val maxLink = center.links.maxOfOrNull { it.third }?.coerceAtLeast(1) ?: 1
    val related = hover?.let { h -> setOf(h) + center.links.filter { it.first == h || it.second == h }.flatMap { listOf(it.first, it.second) } }
    val primary = MaterialTheme.colorScheme.primary
    val tertiary = MaterialTheme.colorScheme.tertiary
    val pill = MaterialTheme.colorScheme.surfaceContainerHighest
    BoxWithConstraints(Modifier.fillMaxWidth().height(if (ring.size > 8) 440.dp else 380.dp)) {
        val w = maxWidth
        val h = maxHeight
        val side = w >= 560.dp // на широком экране подписи у боковых узлов — сбоку
        val rx = if (side) w / 2 - 140.dp else w / 2 - 56.dp
        val ry = h / 2 - 64.dp
        val centerR = 40.dp
        val nodeR = 24.dp
        fun angle(i: Int) = -PI / 2 + 2 * PI * i / ring.size
        val pos = ring.mapIndexed { i, a -> a.id to Pair(w / 2 + rx * cos(angle(i)).toFloat(), h / 2 + ry * sin(angle(i)).toFloat()) }.toMap()

        Canvas(Modifier.fillMaxSize()) {
            val c = Offset(size.width / 2, size.height / 2)
            fun at(id: String) = pos.getValue(id).let { (x, y) -> Offset(x.toPx(), y.toPx()) }
            // Дуги между соавторами: изгиб к центру, чтобы не уходить за край.
            center.links.forEach { (a, b, n) ->
                if (a !in pos || b !in pos) return@forEach
                val p = at(a); val q = at(b)
                val mid = Offset((p.x + q.x) / 2, (p.y + q.y) / 2)
                val ctrl = Offset(mid.x + (c.x - mid.x) * 0.45f, mid.y + (c.y - mid.y) * 0.45f)
                val on = related == null || (a == hover || b == hover)
                drawPath(
                    Path().apply { moveTo(p.x, p.y); quadraticTo(ctrl.x, ctrl.y, q.x, q.y) },
                    tertiary.copy(alpha = if (on) 0.25f + 0.4f * n / maxLink else 0.06f),
                    style = Stroke(width = (1f + 3f * n / maxLink).dp.toPx(), cap = StrokeCap.Round),
                )
            }
            // Лучи от центра: от края центрального круга до края узла.
            ring.forEach { a ->
                val p = at(a.id)
                val dx = p.x - c.x; val dy = p.y - c.y
                val len = sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
                val from = Offset(c.x + dx / len * (centerR.toPx() + 3), c.y + dy / len * (centerR.toPx() + 3))
                val to = Offset(p.x - dx / len * (nodeR.toPx() + 3), p.y - dy / len * (nodeR.toPx() + 3))
                val on = related == null || a.id == hover
                drawLine(
                    primary.copy(alpha = if (on) 0.3f + 0.6f * a.tracks / maxN else 0.08f), from, to,
                    strokeWidth = (1.5f + 8f * a.tracks / maxN).dp.toPx(), cap = StrokeCap.Round,
                )
            }
        }

        // Центр
        Box(Modifier.offset(w / 2 - centerR, h / 2 - centerR)) {
            RemoteImage(vm, center.imageUrl, center.name, Modifier.size(centerR * 2).border(BorderStroke(3.dp, primary), CircleShape), CircleShape)
        }
        Label(center.name, null, w / 2 - 70.dp, h / 2 + centerR + 6.dp, 140.dp, Alignment.Center, pill, bold = true)

        ring.forEachIndexed { i, a ->
            val (x, y) = pos.getValue(a.id)
            val dim = related != null && a.id !in related
            val src = remember(a.id) { MutableInteractionSource() }
            val hovered by src.collectIsHoveredAsState()
            LaunchedEffect(hovered) { if (hovered) hover = a.id else if (hover == a.id) hover = null }
            Box(
                Modifier.offset(x - nodeR, y - nodeR).size(nodeR * 2).alpha(if (dim) 0.35f else 1f).clip(CircleShape)
                    .hoverable(src).clickable { vm.nav.open(Entity.Artist(a.id)) }
                    .then(if (a.id == hover) Modifier.border(BorderStroke(2.5.dp, primary), CircleShape) else Modifier),
            ) { RemoteImage(vm, a.imageUrl, a.name, Modifier.fillMaxSize(), CircleShape) }
            // Подпись — снаружи от центра.
            val cs = cos(angle(i)); val sn = sin(angle(i))
            val count = Fmt.plural(a.tracks.toLong(), "трек", "трека", "треков")
            val lw = 120.dp
            when {
                side && abs(cs) > 0.55 && cs > 0 -> Label(a.name, count, x + nodeR + 6.dp, y - 18.dp, lw, Alignment.CenterStart, pill, dim = dim)
                side && abs(cs) > 0.55 -> Label(a.name, count, x - nodeR - 6.dp - lw, y - 18.dp, lw, Alignment.CenterEnd, pill, dim = dim)
                sn < 0 -> Label(a.name, count, x - lw / 2, y - nodeR - 42.dp, lw, Alignment.BottomCenter, pill, dim = dim)
                else -> Label(a.name, count, x - lw / 2, y + nodeR + 4.dp, lw, Alignment.TopCenter, pill, dim = dim)
            }
        }
    }
}

@Composable
private fun Label(
    name: String, sub: String?, x: Dp, y: Dp, width: Dp, align: Alignment, bg: androidx.compose.ui.graphics.Color,
    bold: Boolean = false, dim: Boolean = false,
) {
    Box(Modifier.offset(x, y).width(width).height(if (sub == null) 24.dp else 38.dp).alpha(if (dim) 0.35f else 1f), contentAlignment = align) {
        Column(
            Modifier.background(bg.copy(alpha = 0.92f), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                name, style = MaterialTheme.typography.labelMedium, fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            )
            sub?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
        }
    }
}
