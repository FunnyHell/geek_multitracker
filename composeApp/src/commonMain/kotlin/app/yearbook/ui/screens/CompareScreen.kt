package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.domain.ActivityCategory
import app.yearbook.social.GroupItem
import app.yearbook.social.ProfileItem
import app.yearbook.social.ProfilePeriod
import app.yearbook.social.SharedProfile
import app.yearbook.social.allDuels
import app.yearbook.social.groupCommon
import app.yearbook.social.matchMatrix
import app.yearbook.social.peakHour
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.WidthClass
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle

/** Цвета участников: «вы» всегда первый. */
private val People = listOf(
    Color(0xFF6C8EF5), Color(0xFFF59E5C), Color(0xFF3DDC97), Color(0xFFE86BB5), Color(0xFFF2C94C),
    Color(0xFF9B7BF7), Color(0xFF4CC9F0), Color(0xFFEF6461),
)
private const val ME = "Вы"

/** Сравнение компании: вы и друзья, которые делятся статистикой. */
@Composable
fun CompareScreen(vm: AppViewModel, preselected: List<String>, width: WidthClass) {
    var profiles by remember { mutableStateOf<Map<String, SharedProfile>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var key by rememberSaveable { mutableStateOf(SharedProfile.YEAR) }
    var off by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(Unit) {
        runCatching {
            val friends = vm.friendProfiles()
            val mine = vm.myProfile()
            linkedMapOf(ME to mine) + friends.filterKeys { preselected.isEmpty() || it in preselected }
        }.onSuccess { profiles = it }.onFailure { error = it.message }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val all = profiles
        if (all == null) {
            if (error != null) EmptyHint("Ошибка: $error") else LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        if (all.size < 2) { EmptyHint("Пока не с кем сравнивать: ни один друг не делится статистикой."); return@Column }
        val color = all.keys.withIndex().associate { (i, u) -> u to People[i % People.size] }

        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(SharedProfile.YEAR to "Год", SharedProfile.MONTH to "Месяц").forEach { (k, label) ->
                FilterChip(k == key, { key = k }, label = { Text(all.getValue(ME).periods[k]?.label ?: label) })
            }
            Box(Modifier.width(12.dp))
            all.keys.forEach { u ->
                FilterChip(
                    u !in off, { off = if (u in off) off - u else if (all.size - off.size > 2) off + u else off },
                    label = { Text(u) }, leadingIcon = { Box(Modifier.size(10.dp).background(color.getValue(u), CircleShape)) },
                )
            }
        }
        val p: Map<String, ProfilePeriod> = all.filterKeys { it !in off }.mapNotNull { (u, sp) -> sp.periods[key]?.let { u to it } }.toMap()
        if (p.size < 2) { EmptyHint("За этот период данных мало."); return@Column }
        val wide = width != WidthClass.COMPACT

        Leaderboard(p, color)
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Leaders(p, color, Modifier.weight(1.2f))
            Matrix(p, color, Modifier.weight(1f))
        } else { Leaders(p, color); Matrix(p, color) }
        CategoryCompare(p, color)
        val groups = listOf(
            Triple("Игры", ActivityCategory.GAMES, groupCommon(p) { it.games }),
            Triple("Артисты", ActivityCategory.MUSIC, groupCommon(p) { it.artists }),
            Triple("Аниме", ActivityCategory.ANIME, groupCommon(p) { it.anime }),
            Triple("Манга", ActivityCategory.MANGA, groupCommon(p) { it.manga }),
            Triple("Фильмы и сериалы", ActivityCategory.MOVIES, groupCommon(p) { it.watched }),
            Triple("Жанры игр", ActivityCategory.GAMES, groupCommon(p) { it.gameGenres }),
            Triple("Жанры музыки", ActivityCategory.MUSIC, groupCommon(p) { it.musicGenres }),
        ).filter { it.third.isNotEmpty() }
        SectionCard("Общее в компании") {
            if (groups.isEmpty()) EmptyHint("Ни одна позиция не встречается в топах у двоих и больше.")
            groups.forEach { (title, cat, items) ->
                Text(title, style = MaterialTheme.typography.titleSmall, color = CategoryColors.of(cat), modifier = Modifier.padding(top = 6.dp))
                items.take(8).forEach { g -> GroupRow(g, color, p.size, {
                    if (title.startsWith("Жанры")) vm.nav.open(app.yearbook.ui.Entity.Genre(if (cat == ActivityCategory.GAMES) app.yearbook.domain.GenreDomain.GAME else app.yearbook.domain.GenreDomain.MUSIC, g.name))
                    else vm.openShared(g.name, g.ref)
                }) }
            }
        }
        Chronotypes(p, color)
    }
}

/** Кто сколько: общий рейтинг по часам. */
@Composable
private fun Leaderboard(p: Map<String, ProfilePeriod>, color: Map<String, Color>) {
    val sorted = p.entries.sortedByDescending { it.value.totalMs }
    val max = sorted.first().value.totalMs.coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    SectionCard("Рейтинг по времени") {
        sorted.forEachIndexed { i, (u, pp) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(listOf("🥇", "🥈", "🥉").getOrElse(i) { "${i + 1}." }, Modifier.width(28.dp), textAlign = TextAlign.Center)
                Text(u, Modifier.width(110.dp), fontWeight = if (u == ME) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.weight(1f).height(14.dp).background(track, RoundedCornerShape(7.dp))) {
                    Box(Modifier.fillMaxWidth((pp.totalMs.toFloat() / max).coerceIn(0.02f, 1f)).height(14.dp).background(color.getValue(u), RoundedCornerShape(7.dp)))
                }
                Text(Fmt.hoursShort(pp.totalMs), Modifier.width(70.dp), textAlign = TextAlign.End, style = NumberStyle.copy(fontSize = MaterialTheme.typography.titleMedium.fontSize))
            }
        }
        EmptyHint("${p.size} участника(ов) · вместе ${Fmt.hours(p.values.sumOf { it.totalMs })}")
    }
}

/** Лидер в каждой метрике и значения всех: таблица прокручивается вбок, если участников много. */
@Composable
private fun Leaders(p: Map<String, ProfilePeriod>, color: Map<String, Color>, modifier: Modifier = Modifier) {
    val users = p.keys.toList()
    val first = p.getValue(users[0])
    val values = users.associateWith { u -> allDuels(p.getValue(u), first).associate { it.title to it.mine } }
    val metrics = allDuels(first, first).map { it.title to it.isTime }.filter { (t, _) -> users.any { (values.getValue(it)[t] ?: 0) > 0 } }
    val wins = users.associateWith { 0 }.toMutableMap()
    SectionCard("Лидеры", modifier) {
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row { Box(Modifier.width(150.dp)); users.forEach { u -> Text(u, Modifier.width(72.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium, color = color.getValue(u), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
                metrics.forEach { (title, isTime) ->
                    val row = users.associateWith { values.getValue(it)[title] ?: 0L }
                    val best = row.values.maxOrNull() ?: 0L
                    if (best > 0) row.filterValues { it == best }.keys.forEach { wins[it] = wins.getValue(it) + 1 }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.width(150.dp), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                        users.forEach { u ->
                            val v = row.getValue(u)
                            val lead = best > 0 && v == best
                            Text(
                                if (isTime) Fmt.hoursShort(v) else v.toString(), Modifier.width(72.dp), textAlign = TextAlign.End, maxLines = 1,
                                fontWeight = if (lead) FontWeight.Bold else FontWeight.Normal,
                                color = if (lead) color.getValue(u) else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        val champ = wins.maxByOrNull { it.value }
        champ?.let { (u, w) -> EmptyHint("Больше всего первых мест: ${if (u == ME) "у вас" else u} — $w из ${metrics.size}.") }
    }
}

/** Попарная совместимость вкусов: сетка с подсветкой самой похожей пары. */
@Composable
private fun Matrix(p: Map<String, ProfilePeriod>, color: Map<String, Color>, modifier: Modifier = Modifier) {
    val m = matchMatrix(p)
    val users = p.keys.toList()
    var sel by remember { mutableStateOf<Pair<String, String>?>(null) }
    SectionCard("Совместимость вкусов", modifier) {
        if (m.isEmpty()) { EmptyHint("Топы пустые: сравнивать нечего."); return@SectionCard }
        val best = m.maxByOrNull { it.value }!!
        Text(
            (sel ?: best.key).let { (a, b) -> "$a и $b: ${((m[a to b] ?: m[b to a] ?: 0.0) * 100).toInt()}% общего" + if (sel == null) " — самая похожая пара" else "" },
            style = MaterialTheme.typography.bodyMedium,
        )
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    Box(Modifier.width(70.dp))
                    users.forEach { Text(it, Modifier.width(48.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis, color = color.getValue(it)) }
                }
                users.forEach { a ->
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(a, Modifier.width(70.dp), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = color.getValue(a))
                        users.forEach { b ->
                            val v = if (a == b) null else m[a to b] ?: m[b to a]
                            val bg = MaterialTheme.colorScheme.primary.copy(alpha = ((v ?: 0.0) * 1.6).toFloat().coerceIn(0.06f, 0.95f))
                            Box(
                                Modifier.size(48.dp, 32.dp).clip(RoundedCornerShape(6.dp))
                                    .background(if (v == null) MaterialTheme.colorScheme.surfaceContainerHigh else bg)
                                    .then(if (v != null) Modifier.clickable { sel = a to b } else Modifier)
                                    .pointerInput(a, b) {
                                        awaitPointerEventScope {
                                            while (true) {
                                                val e = awaitPointerEvent()
                                                if (v != null && e.type == PointerEventType.Enter) sel = a to b
                                                if (e.type == PointerEventType.Exit && sel == (a to b)) sel = null
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) { Text(v?.let { "${(it * 100).toInt()}%" } ?: "—", style = MaterialTheme.typography.labelMedium) }
                        }
                    }
                }
            }
        }
    }
}

/** Разделы: у каждого участника своя полоса в одном масштабе. */
@Composable
private fun CategoryCompare(p: Map<String, ProfilePeriod>, color: Map<String, Color>) {
    val cats = p.values.flatMap { it.byCategory.keys }.distinct().sortedByDescending { c -> p.values.sumOf { it.byCategory[c] ?: 0 } }
    if (cats.isEmpty()) return
    var cat by remember { mutableStateOf(cats.first()) }
    val max = p.values.maxOf { it.byCategory[cat] ?: 0 }.coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    SectionCard("По разделам") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            cats.forEach { c -> FilterChip(c == cat, { cat = c }, label = { Text(Fmt.category(c)) }, leadingIcon = { Box(Modifier.size(10.dp).background(CategoryColors.of(c), CircleShape)) }) }
        }
        p.entries.sortedByDescending { it.value.byCategory[cat] ?: 0 }.forEach { (u, pp) ->
            val v = pp.byCategory[cat] ?: 0
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(u, Modifier.width(100.dp), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f).height(12.dp).background(track, RoundedCornerShape(6.dp))) {
                    Box(Modifier.fillMaxWidth((v.toFloat() / max).coerceIn(0.01f, 1f)).height(12.dp).background(color.getValue(u), RoundedCornerShape(6.dp)))
                }
                Text(Fmt.hoursShort(v), Modifier.width(70.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun GroupRow(g: GroupItem, color: Map<String, Color>, total: Int, onOpen: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(g.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Точки участников: у кого есть в топе.
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            color.forEach { (u, c) -> Box(Modifier.size(9.dp).background(if (u in g.byUser) c else c.copy(alpha = 0.15f), CircleShape)) }
        }
        Text("${g.byUser.size} из $total", Modifier.width(54.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(Fmt.hoursShort(g.byUser.values.sum()), Modifier.width(60.dp), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall)
    }
}

/** Кто когда играет: пик по часам у каждого и общее «окно» для совместной игры. */
@Composable
private fun Chronotypes(p: Map<String, ProfilePeriod>, color: Map<String, Color>) {
    val peaks = p.mapNotNull { (u, pp) -> peakHour(pp.hours)?.let { u to it } }
    if (peaks.size < 2) return
    // Час, когда активнее всего вся компания (сумма нормированных распределений).
    val together = (0 until 24).maxByOrNull { h -> p.values.sumOf { pp -> val mx = pp.hours.maxOrNull()?.coerceAtLeast(1) ?: 1; (pp.hours.getOrElse(h) { 0 }.toDouble() / mx) } }
    SectionCard("Когда вы все онлайн") {
        together?.let { Text("Лучшее время собраться: $it:00–${it + 1}:00", style = MaterialTheme.typography.titleSmall) }
        Box(Modifier.fillMaxWidth().height(34.dp)) {
            Row(Modifier.fillMaxSize()) { (0 until 24).forEach { h -> Box(Modifier.weight(1f).fillMaxSize().background(if (h == together) MaterialTheme.colorScheme.primary.copy(alpha = 0.25f) else Color.Transparent)) } }
            Row(Modifier.fillMaxSize()) {
                (0 until 24).forEach { h ->
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        peaks.filter { it.second == h }.forEach { (u, _) -> Box(Modifier.size(8.dp).background(color.getValue(u), CircleShape)) }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth()) { (0 until 24).forEach { h -> Text(if (h % 3 == 0) "$h" else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        EmptyHint(peaks.joinToString(" · ") { (u, h) -> "$u — пик в $h:00" })
    }
}
