package app.yearbook.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.collector.deadlock.ActiveMatch
import app.yearbook.collector.deadlock.Deadlock
import app.yearbook.collector.deadlock.DlHero
import app.yearbook.collector.deadlock.LiveEvent
import app.yearbook.collector.deadlock.LiveExtra
import app.yearbook.collector.deadlock.LivePlayer
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.WidthClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.withContext
import kotlin.math.abs

private fun teamName(t: Int) = when (t) { 2 -> "Янтарь"; 3 -> "Сапфир"; else -> "Команда $t" }
private fun teamColor(t: Int) = when (t) { 2 -> Color(0xFFE0A33E); 3 -> Color(0xFF5B8DEF); else -> Color.Gray }

/** Состояние трансляции матча: игроки приходят потоком, пока карточка на экране. */
private class LiveFeed {
    var players by mutableStateOf<List<LivePlayer>>(emptyList())
    var status by mutableStateOf<String?>(null)
}

@Composable
private fun rememberLiveFeed(vm: AppViewModel, matchId: Long, on: Boolean): LiveFeed {
    val feed = remember(matchId) { LiveFeed() }
    LaunchedEffect(matchId, on) {
        if (!on) return@LaunchedEffect
        feed.status = "Подключаемся к трансляции…"
        var stop = false
        while (!stop) {
            vm.graph.deadlockLive.stream(matchId).catch { emit(LiveEvent.Status("Нет связи с трансляцией — пробуем ещё раз…")) }.collect { e ->
                when (e) {
                    is LiveEvent.Status -> if (feed.players.isEmpty()) feed.status = e.message
                    is LiveEvent.Players -> { feed.players = e.players; feed.status = null }
                    is LiveEvent.Failed -> { feed.status = e.message; stop = true }
                }
            }
            if (!stop) delay(15_000) // поток оборвался — тот же матч берётся из кэша сервиса
        }
    }
    return feed
}

/**
 * Мой идущий матч: номер — из console.log игры, состав и счёт — из трансляции.
 * После конца матча статистика обновляется сама (API нужно пару минут, чтобы его забрать).
 */
@Composable
internal fun MyLiveCard(vm: AppViewModel, me: Long, heroes: Map<Int, DlHero>, seed: ActiveMatch?, width: WidthClass, onMatchEnded: () -> Unit) {
    val match by vm.platform.deadlockMatch.collectAsState()
    val noCondebug by vm.platform.deadlockNoCondebug.collectAsState()
    val m = match
    if (m == null || noCondebug || (m.ended && vm.graph.clock.nowMs() - m.startedAtMs > 3 * 3600_000L)) {
        // Без лога свой матч виден, только если он попал во вкладку «Наблюдать».
        if (seed != null) {
            OtherLiveCard(vm, seed, listOf(me), mapOf(me to "Ваш матч"), me, heroes, width)
        } else if (noCondebug || vm.platform.deadlockLogFound == false) SectionCard("Чтобы видеть свой матч live") {
            EmptyHint("Steam → Deadlock → Свойства → Параметры запуска: добавьте -condebug" + if (noCondebug) " и перезапустите игру." else ".")
            TextButton(onClick = { vm.platform.copyToClipboard("-condebug") }) { Text("Скопировать -condebug") }
        }
        return
    }
    val feed = rememberLiveFeed(vm, m.matchId, on = !m.ended)
    LaunchedEffect(m.matchId, m.ended) { if (m.ended) { delay(120_000); onMatchEnded() } }
    LiveBoard(
        vm, if (m.ended) "Матч завершён" else "● Ваш матч", m.matchId, m.startedAtMs, m.ended,
        feed.players.ifEmpty { seed?.takeIf { it.matchId == m.matchId }?.players.orEmpty() }, null,
        if (m.ended) "Статистика обновится через пару минут." else feed.status, me, me, heroes, width, connected = feed.players.isNotEmpty(), onConnect = null,
    )
}

/** Матч другого игрока или напарника: состав виден сразу, счёт по игрокам — после подключения к трансляции. */
@Composable
internal fun OtherLiveCard(
    vm: AppViewModel, m: ActiveMatch, who: List<Long>, names: Map<Long, String?>, me: Long?, heroes: Map<Int, DlHero>, width: WidthClass,
) {
    // Подключение — по кнопке: без ключа сервис даёт 6 новых матчей в час.
    var on by rememberSaveable(m.matchId) { mutableStateOf(false) }
    val feed = rememberLiveFeed(vm, m.matchId, on)
    val title = who.mapNotNull { names[it] }.joinToString(", ").ifEmpty { "Идёт матч" }
    LiveBoard(
        vm, "● $title", m.matchId, m.startS * 1000, false, feed.players.ifEmpty { m.players }, m.souls.takeIf { feed.players.isEmpty() },
        feed.status, me, who.firstOrNull(), heroes, width, connected = feed.players.isNotEmpty(), onConnect = if (on) null else ({ on = true }),
    )
}

/** [focus] — чей это матч (команда показывается первой), [me] — мой аккаунт: от него считаются «с вами» и «против вас». */
@Composable
private fun LiveBoard(
    vm: AppViewModel, title: String, matchId: Long, startedAtMs: Long, ended: Boolean, players: List<LivePlayer>, teamSouls: Map<Int, Int>?, status: String?,
    me: Long?, focus: Long?, heroes: Map<Int, DlHero>, width: WidthClass, connected: Boolean, onConnect: (() -> Unit)?,
) {
    var now by remember { mutableStateOf(vm.graph.clock.nowMs()) }
    LaunchedEffect(Unit) { while (true) { now = vm.graph.clock.nowMs(); delay(15_000) } }
    var extra by remember(matchId) { mutableStateOf<Map<Long, LiveExtra>>(emptyMap()) }
    var names by remember(matchId) { mutableStateOf<Map<Long, Pair<String, String?>>>(emptyMap()) }
    val known = players.map { it.accountId to it.heroId }.sortedBy { it.first }
    LaunchedEffect(matchId, known) {
        if (known.size < 2) return@LaunchedEffect
        names = runCatching { withContext(Dispatchers.Default) { vm.graph.deadlock.profiles(known.map { it.first }) } }.getOrDefault(names)
        extra = runCatching { withContext(Dispatchers.Default) { vm.graph.deadlock.liveExtra(me ?: 0, known, matchId) } }.getOrDefault(extra)
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth(),
        border = if (ended) null else BorderStroke(1.5.dp, DlLive.copy(alpha = 0.7f)),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = if (ended) Color.Unspecified else DlLive,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (!ended && startedAtMs > 0) Text("${((now - startedAtMs) / 60_000).coerceAtLeast(0)} мин", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (onConnect != null) Button(onClick = onConnect) { Text("Смотреть live") }
            }
            status?.let { EmptyHint(it) }
            if (players.isEmpty()) return@Column
            val first = players.firstOrNull { it.accountId == focus }?.team
            val teams = players.groupBy { it.team }.toList().sortedBy { (t, _) -> if (t == first) -1 else t }
            val souls = teams.associate { (t, l) -> t to (teamSouls?.get(t) ?: l.sumOf { it.netWorth }) }
            if (teams.size == 2 && souls.values.sum() > 0) SoulsBar(teams[0].first, teams[1].first, souls)
            val top = players.maxOf { it.netWorth }.coerceAtLeast(1)
            @Composable
            fun team(t: Int, list: List<LivePlayer>, m: Modifier) = Column(m, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(teamName(t), style = MaterialTheme.typography.titleSmall, color = teamColor(t))
                list.sortedByDescending { it.netWorth }.forEach { p ->
                    LivePlayerRow(vm, p, names[p.accountId]?.first ?: p.name, heroes[p.heroId], extra[p.accountId], p.accountId == focus, p.accountId == me, connected, top)
                }
            }
            if (width == WidthClass.COMPACT) teams.forEach { (t, l) -> team(t, l, Modifier.fillMaxWidth()) }
            else Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) { teams.forEach { (t, l) -> team(t, l, Modifier.weight(1f)) } }
            if (connected && !ended) EmptyHint("Трансляция Valve отстаёт на 1–2 минуты.")
        }
    }
}

@Composable
private fun SoulsBar(a: Int, b: Int, souls: Map<Int, Int>) {
    val sa = souls[a] ?: 0
    val sb = souls[b] ?: 0
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(Fmt.grouped(sa.toLong()), fontWeight = FontWeight.Bold, color = teamColor(a))
        Text(
            if (sa == sb) "души поровну" else "${teamName(if (sa > sb) a else b)} впереди на ${Fmt.grouped(abs(sa - sb).toLong())} душ", Modifier.weight(1f),
            textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(Fmt.grouped(sb.toLong()), fontWeight = FontWeight.Bold, color = teamColor(b))
    }
    Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))) {
        Box(Modifier.weight(sa.coerceAtLeast(1).toFloat()).fillMaxHeight().background(teamColor(a)))
        Box(Modifier.weight(sb.coerceAtLeast(1).toFloat()).fillMaxHeight().background(teamColor(b)))
    }
}

@Composable
private fun LivePlayerRow(
    vm: AppViewModel, p: LivePlayer, name: String, hero: DlHero?, x: LiveExtra?, focus: Boolean, isMe: Boolean, scores: Boolean, topSouls: Int,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (focus) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(enabled = !isMe && p.accountId > 0) { vm.nav.open(Entity.DeadlockPlayer(p.accountId)) }.padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RemoteImage(vm, hero?.icon, hero?.name, Modifier.size(36.dp), RoundedCornerShape(8.dp))
        Column(Modifier.weight(1f)) {
            Text(name.ifBlank { "#${p.accountId}" }, fontWeight = if (focus) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val bits = buildList {
                hero?.name?.let { add(it) }
                if (x != null && x.heroMatches > 0) add("${x.heroMatches} матч., ${pct(x.heroWins.toDouble() / x.heroMatches)}")
                if (x != null && !isMe && x.withYou > 0) add("с вами ${x.withYou}")
                if (x != null && !isMe && x.againstYou > 0) add("против вас ${x.againstYou}")
            }
            Text(bits.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (scores) Box(
                Modifier.padding(top = 3.dp).fillMaxWidth((p.netWorth.toFloat() / topSouls).coerceIn(0f, 1f)).height(3.dp).background(teamColor(p.team), RoundedCornerShape(2.dp)),
            )
        }
        Deadlock.rankImage(x?.badge)?.let { RemoteImage(vm, it, Deadlock.rankName(x?.badge), Modifier.size(30.dp), contentScale = ContentScale.Fit) }
        if (scores) Column(horizontalAlignment = Alignment.End) {
            Text("${p.kills} / ${p.deaths} / ${p.assists}", fontWeight = FontWeight.Medium, maxLines = 1)
            Text("${Fmt.grouped(p.netWorth.toLong())} · ур. ${p.level}", style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1)
        }
        if (p.accountId > 0) SteamLink(vm, p.accountId)
    }
}
