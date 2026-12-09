package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.Settings
import app.yearbook.collector.deadlock.Bucket
import app.yearbook.collector.deadlock.Deadlock
import app.yearbook.collector.deadlock.DlMatch
import app.yearbook.collector.deadlock.DlMode
import app.yearbook.collector.deadlock.DlPeriod
import app.yearbook.collector.deadlock.DlReport
import app.yearbook.collector.deadlock.HeroLine
import app.yearbook.collector.deadlock.PlayerLine
import app.yearbook.core.Calendar
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val Win = Color(0xFF4CAF7A)
private val Loss = Color(0xFFE06464)

private fun pct(x: Double) = "${(x * 100).roundToInt()}%"
private fun one(x: Double) = ((x * 10).roundToInt() / 10.0).toString()
private fun wrColor(x: Double, n: Int) = when {
    n < 3 -> Color.Unspecified
    x >= 0.55 -> Win
    x < 0.45 -> Loss
    else -> Color.Unspecified
}
private val MON = listOf("янв", "фев", "мар", "апр", "мая", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
private fun dayOf(vm: AppViewModel, ms: Long): String {
    val d = Calendar.localDate(ms, vm.graph.clock.utcOffsetMinutes(ms))
    return "${d.day} ${MON[d.month - 1]} ${d.year}"
}
private fun timeOf(vm: AppViewModel, ms: Long): String {
    val local = Calendar.localHour(ms, vm.graph.clock.utcOffsetMinutes(ms)) * 60L + (Calendar.localMs(ms, vm.graph.clock.utcOffsetMinutes(ms)) / 60_000).mod(60L)
    return "${local / 60}:${(local % 60).toString().padStart(2, '0')}"
}
private fun dur(s: Long) = if (s >= 3600) "${s / 3600} ч ${(s % 3600) / 60} мин" else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"

/** Статистика Deadlock: винрейт, герои, напарники, соперники, время суток и ранг — по deadlock-api.com. */
@Composable
fun DeadlockScreen(vm: AppViewModel, width: WidthClass) {
    var account by remember {
        mutableStateOf(
            vm.graph.settings[Settings.DEADLOCK_ACCOUNT]?.toLongOrNull() ?: vm.graph.settings[Settings.STEAM_ID]?.let(Deadlock::accountId),
        )
    }
    var period by rememberSaveable { mutableStateOf(DlPeriod.ALL) }
    var mode by rememberSaveable { mutableStateOf(DlMode.ALL) }
    var reload by remember { mutableIntStateOf(0) }
    var report by remember { mutableStateOf<DlReport?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(account, period, mode, reload) {
        val id = account ?: return@LaunchedEffect
        status = "…"
        val now = vm.graph.clock.nowMs()
        runCatching {
            withContext(Dispatchers.Default) {
                vm.graph.deadlock.report(id, period, mode, now, vm.graph.clock.utcOffsetMinutes(now), refresh = reload > 0)
            }
        }.onSuccess { report = it; status = null }.onFailure { status = "Не удалось загрузить: ${it.message}" }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        AccountCard(vm, account, report) { account = it; report = null }
        if (account == null) return@Column
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DlPeriod.entries.forEach { p -> FilterChip(p == period, { period = p }, label = { Text(p.title) }) }
            Box(Modifier.width(8.dp))
            DlMode.entries.forEach { m -> FilterChip(m == mode, { mode = m }, label = { Text(m.title) }) }
            TextButton(onClick = { reload++ }) { Text("Обновить") }
        }
        StatusMessage(status)
        val r = report ?: return@Column
        if (r.matches == 0) {
            EmptyHint("За этот период матчей нет. Если вы играли, а здесь пусто — профиль Steam может быть закрыт: deadlock-api.com видит матчи открытых профилей и тех, с кем вы играли.")
            return@Column
        }
        Summary(r)
        val wide = width != WidthClass.COMPACT
        SectionCard("Герои") { r.heroes.forEach { HeroRow(vm, it) } }
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) { Players("С кем играете чаще всего", "В одной команде (включая случайных)", r.mates, vm) }
            Column(Modifier.weight(1f)) { Players("Против кого чаще всего", "Винрейт — ваш, в матчах против него", r.enemies, vm) }
        } else {
            Players("С кем играете чаще всего", "В одной команде (включая случайных)", r.mates, vm)
            Players("Против кого чаще всего", "Винрейт — ваш, в матчах против него", r.enemies, vm)
        }
        if (r.party.isNotEmpty()) Players("В группе", "Матчи, где вы были в одном пати", r.party, vm)
        if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) { Buckets("По времени суток", r.byHour.filter { it.matches > 0 }.map { it.copy(label = "${it.label}:00") }) }
            Column(Modifier.weight(1f)) {
                Buckets("По дням недели", r.byWeekday)
                Box(Modifier.height(12.dp))
                Buckets("По длительности матча", r.byLength)
            }
        } else {
            Buckets("По времени суток", r.byHour.filter { it.matches > 0 }.map { it.copy(label = "${it.label}:00") })
            Buckets("По дням недели", r.byWeekday)
            Buckets("По длительности матча", r.byLength)
        }
        if (r.byMonth.size > 1) Buckets("По месяцам", r.byMonth)
        RankHistory(vm, r)
        r.best?.let { b -> SectionCard("Лучший матч") { MatchRow(vm, r, b) } }
        SectionCard("Последние матчи") {
            r.recent.forEach { MatchRow(vm, r, it) }
        }
        EmptyHint("Данные: deadlock-api.com (открытый проект сообщества). Урон, точность и MVP есть не для всех матчей — только для тех, что API успел разобрать.")
    }
}

@Composable
private fun AccountCard(vm: AppViewModel, account: Long?, report: DlReport?, onAccount: (Long?) -> Unit) {
    var edit by remember { mutableStateOf(account == null) }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    SectionCard("Deadlock") {
        if (report != null && !edit) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            RemoteImage(vm, report.avatar, null, Modifier.size(56.dp), CircleShape)
            Column(Modifier.weight(1f)) {
                Text(report.name ?: "Аккаунт ${report.accountId}", style = MaterialTheme.typography.titleLarge)
                Text(Deadlock.rankName(report.badge)?.let { "Ранг: $it" } ?: "Ранг не определён", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { edit = true }) { Text("Другой аккаунт") }
        }
        if (edit || account == null) {
            EmptyHint("Ссылка на профиль Steam (steamcommunity.com/profiles/…), SteamID64 или код друга. Если в настройках подключён Steam — аккаунт подставится сам.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(input, { input = it; error = null }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("76561198…") })
                Button(onClick = {
                    val id = Deadlock.accountId(input)
                    if (id == null) error = "Не похоже на SteamID или ссылку на профиль (ссылки вида /id/имя не подходят — нужна с номером)"
                    else { vm.graph.settings[Settings.DEADLOCK_ACCOUNT] = id.toString(); edit = false; onAccount(id) }
                }) { Text("Показать") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun Tile(value: String, label: String, color: Color = Color.Unspecified) {
    Column(Modifier.widthIn(min = 120.dp).padding(end = 16.dp, bottom = 8.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Summary(r: DlReport) {
    SectionCard("Итог") {
        FlowRow {
            Tile(Fmt.grouped(r.matches.toLong()), "матчей · ${r.wins} побед, ${r.matches - r.wins} поражений")
            Tile(pct(r.winrate), "винрейт", wrColor(r.winrate, r.matches))
            Tile(one(r.kda), "KDA")
            Tile("${one(r.kills.toDouble() / r.matches)} / ${one(r.deaths.toDouble() / r.matches)} / ${one(r.assists.toDouble() / r.matches)}", "убийства / смерти / помощь за матч")
            Tile(Fmt.grouped(r.avgSoulsPerMin.roundToInt().toLong()), "душ в минуту")
            Tile(one(r.avgLastHits), "добито крипов за матч")
            Tile(dur(r.timeS), "в матчах")
            Tile(dur(r.avgDurationS.toLong()), "средний матч")
            Tile(
                if (r.streakNow >= 0) "${r.streakNow} W" else "${-r.streakNow} L", "текущая серия",
                if (r.streakNow >= 3) Win else if (r.streakNow <= -3) Loss else Color.Unspecified,
            )
            Tile("${r.bestWinStreak} / ${r.worstLossStreak}", "рекорд серий побед / поражений")
            if (r.abandons > 0) Tile(r.abandons.toString(), "покинутых матчей", Loss)
        }
    }
}

@Composable
private fun WinBar(winrate: Double, modifier: Modifier = Modifier) {
    Box(modifier.height(6.dp).background(Loss.copy(alpha = 0.35f), RoundedCornerShape(3.dp))) {
        Box(Modifier.fillMaxWidth(winrate.toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(Win, RoundedCornerShape(3.dp)))
    }
}

@Composable
private fun HeroRow(vm: AppViewModel, h: HeroLine) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            RemoteImage(vm, h.hero?.icon, h.hero?.name, Modifier.size(36.dp), RoundedCornerShape(8.dp))
            Column(Modifier.weight(1f)) {
                Text(h.hero?.name ?: "Герой ${h.heroId}", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    "${Fmt.plural(h.matches.toLong(), "матч", "матча", "матчей")} · KDA ${one(h.kda)} · " +
                        "${one(h.kills.toDouble() / h.matches)}/${one(h.deaths.toDouble() / h.matches)}/${one(h.assists.toDouble() / h.matches)} · " +
                        "${Fmt.grouped(h.soulsPerMin.roundToInt().toLong())} душ/мин",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column(Modifier.width(90.dp), horizontalAlignment = Alignment.End) {
                Text(pct(h.winrate), fontWeight = FontWeight.Bold, color = wrColor(h.winrate, h.matches))
                WinBar(h.winrate, Modifier.width(80.dp))
            }
        }
        if (open) {
            val d = h.detail
            Text(
                buildString {
                    append("Время: ${dur(h.timeS)} · последний матч ${dayOf(vm, h.lastPlayedS * 1000)}")
                    if (d != null) {
                        append("\nУрон по игрокам ${Fmt.grouped(d.damagePerMin.roundToInt().toLong())}/мин · получено ${Fmt.grouped(d.damageTakenPerMin.roundToInt().toLong())}/мин")
                        append(" · по объектам ${Fmt.grouped(d.objDamagePerMin.roundToInt().toLong())}/мин")
                        append("\nТочность ${pct(d.accuracy)} · в голову ${pct(d.critRate)} · добивания ${one(d.lastHitsPerMin)}/мин · денаи ${one(d.deniesPerMatch)} за матч")
                        if (d.mvpRated > 0) append("\nMVP: ${d.mvp} из ${d.mvpRated} оценённых матчей")
                    } else append("\nПодробных показателей (урон, точность) по этому герою пока нет.")
                },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 46.dp, top = 4.dp),
            )
        }
    }
}

@Composable
private fun Players(title: String, hint: String, list: List<PlayerLine>, vm: AppViewModel) {
    SectionCard(title) {
        EmptyHint(hint)
        if (list.isEmpty()) EmptyHint("Нет данных.")
        list.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RemoteImage(vm, p.avatar, null, Modifier.size(28.dp), CircleShape)
                Text(p.name ?: "#${p.accountId}", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${p.matches}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(pct(p.winrate), Modifier.width(48.dp), fontWeight = FontWeight.Bold, color = wrColor(p.winrate, p.matches))
            }
        }
    }
}

@Composable
private fun Buckets(title: String, list: List<Bucket>) {
    SectionCard(title) {
        val maxN = list.maxOfOrNull { it.matches }?.coerceAtLeast(1) ?: 1
        list.forEach { b ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(b.label, Modifier.width(72.dp), style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f)) {
                    LinearProgressIndicator(
                        progress = { b.matches.toFloat() / maxN }, modifier = Modifier.fillMaxWidth().height(8.dp),
                        color = wrColor(b.winrate, b.matches).takeIf { it != Color.Unspecified } ?: MaterialTheme.colorScheme.primary,
                    )
                }
                Text("${b.matches}", Modifier.width(36.dp), style = MaterialTheme.typography.bodySmall)
                Text(if (b.matches == 0) "—" else pct(b.winrate), Modifier.width(40.dp), style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
        }
        EmptyHint("Полоса — число матчей, цвет и % — винрейт.")
    }
}

@Composable
private fun RankHistory(vm: AppViewModel, r: DlReport) {
    // Только изменения значка: «Archon 3 → Archon 4 (12 мар)».
    val changes = r.rankHistory.fold(mutableListOf<Pair<Long, Int>>()) { acc, p -> if (acc.lastOrNull()?.second != p.second) acc += p; acc }
    if (changes.size < 2) return
    SectionCard("Ранг") {
        changes.takeLast(12).reversed().forEach { (t, b) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                Text(Deadlock.rankName(b) ?: "$b", Modifier.weight(1f))
                Text(dayOf(vm, t * 1000), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MatchRow(vm: AppViewModel, r: DlReport, m: DlMatch) {
    val hero = r.heroesById[m.heroId]
    Row(
        Modifier.fillMaxWidth().clickable { vm.platform.openUrl("https://statlocker.gg/match/${m.id}") }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(width = 4.dp, height = 32.dp).background(if (m.win) Win else Loss, RoundedCornerShape(2.dp)))
        RemoteImage(vm, hero?.icon, hero?.name, Modifier.size(32.dp), RoundedCornerShape(6.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${hero?.name ?: "Герой ${m.heroId}"} · ${if (m.win) "победа" else "поражение"}${if (m.ranked) " · рейтинг" else ""}",
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${dayOf(vm, m.startS * 1000)} ${timeOf(vm, m.startS * 1000)} · ${dur(m.durationS.toLong())} · " +
                    "${Fmt.grouped(m.netWorth.toLong())} душ · ур. ${m.level}",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("${m.kills}/${m.deaths}/${m.assists}", fontWeight = FontWeight.Medium)
    }
}
