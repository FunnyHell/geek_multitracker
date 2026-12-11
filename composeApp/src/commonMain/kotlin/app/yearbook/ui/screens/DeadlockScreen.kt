package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.yearbook.Settings
import app.yearbook.collector.deadlock.ActiveMatch
import app.yearbook.collector.deadlock.Bucket
import app.yearbook.collector.deadlock.Deadlock
import app.yearbook.collector.deadlock.DlHero
import app.yearbook.collector.deadlock.DlMatch
import app.yearbook.collector.deadlock.DlMode
import app.yearbook.collector.deadlock.DlPeriod
import app.yearbook.collector.deadlock.DlPlayer
import app.yearbook.collector.deadlock.DlReport
import app.yearbook.collector.deadlock.HeroLine
import app.yearbook.collector.deadlock.PlayerLine
import app.yearbook.core.Calendar
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.RemoteImage
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.hoverTap
import app.yearbook.ui.theme.NumberStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

internal val DlWin = Color(0xFF4CAF7A)
internal val DlLoss = Color(0xFFE06464)
internal val DlLive = Color(0xFFE5484D)

internal fun pct(x: Double) = "${(x * 100).roundToInt()}%"
private fun one(x: Double) = ((x * 10).roundToInt() / 10.0).toString()
private fun big(x: Double) = Fmt.grouped(x.roundToInt().toLong())
private fun wrColor(x: Double, n: Int) = when {
    n < 3 -> Color.Unspecified
    x >= 0.55 -> DlWin
    x < 0.45 -> DlLoss
    else -> Color.Unspecified
}
private fun dayOf(vm: AppViewModel, ms: Long): String {
    val d = Calendar.localDate(ms, vm.graph.clock.utcOffsetMinutes(ms))
    return "${d.day} ${Fmt.monthsShort[d.month - 1]} ${d.year}"
}
private fun timeOf(vm: AppViewModel, ms: Long): String {
    val local = (Calendar.localMs(ms, vm.graph.clock.utcOffsetMinutes(ms)) / 60_000).mod(1440L)
    return "${local / 60}:${(local % 60).toString().padStart(2, '0')}"
}
private fun dur(s: Long) = if (s >= 3600) "${s / 3600} ч ${(s % 3600) / 60} мин" else "${s / 60}:${(s % 60).toString().padStart(2, '0')}"

private fun AppViewModel.myDeadlockAccount(): Long? =
    graph.settings[Settings.DEADLOCK_ACCOUNT]?.toLongOrNull() ?: graph.settings[Settings.STEAM_ID]?.let(Deadlock::accountId)

/**
 * Статистика Deadlock по deadlock-api.com: винрейт, герои, напарники, соперники, время и ранг.
 * [viewing] — чужой профиль; null — свой.
 */
@Composable
fun DeadlockScreen(vm: AppViewModel, width: WidthClass, viewing: Long? = null) {
    var mine by remember { mutableStateOf(vm.myDeadlockAccount()) }
    val account = viewing ?: mine
    val isMe = viewing == null || viewing == mine
    var period by rememberSaveable { mutableStateOf(DlPeriod.ALL) }
    var mode by rememberSaveable { mutableStateOf(DlMode.ALL) }
    var reload by remember { mutableIntStateOf(0) }
    var report by remember(account) { mutableStateOf<DlReport?>(null) }
    var heroes by remember { mutableStateOf<Map<Int, DlHero>>(emptyMap()) }
    var active by remember(account) { mutableStateOf<List<ActiveMatch>>(emptyList()) }
    var status by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { heroes = runCatching { withContext(Dispatchers.Default) { vm.graph.deadlock.heroes() } }.getOrDefault(emptyMap()) }
    LaunchedEffect(account, period, mode, reload) {
        val id = account ?: return@LaunchedEffect
        status = "…"
        val now = vm.graph.clock.nowMs()
        try {
            report = withContext(Dispatchers.Default) {
                vm.graph.deadlock.report(id, period, mode, now, vm.graph.clock.utcOffsetMinutes(now), refresh = reload > 0)
            }
            status = null
        } catch (e: CancellationException) {
            throw e // сменили фильтр — результат покажет следующий запуск
        } catch (e: Exception) {
            status = "Ошибка: ${e.message}"
        }
    }
    // Кто из этого профиля и его напарников сейчас в матче.
    val circle = report?.let { r -> (r.party + r.mates).map { it.accountId }.distinct() }.orEmpty()
    LaunchedEffect(account, circle) {
        val id = account ?: return@LaunchedEffect
        while (true) {
            runCatching { withContext(Dispatchers.Default) { vm.graph.deadlock.active(listOf(id) + circle) } }.onSuccess { active = it }
            delay(60_000)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ProfileCard(vm, report, isMe, viewing == null, account) { id ->
            vm.graph.settings[Settings.DEADLOCK_ACCOUNT] = id.toString(); mine = id
        }
        if (account == null) return@Column
        if (viewing == null) MyLiveCard(vm, account, heroes, active.firstOrNull { m -> m.players.any { it.accountId == account } }, width) { reload++ }
        val names = report?.let { r -> (r.party + r.mates).associate { it.accountId to it.name } }.orEmpty() + (account to report?.name)
        active.filter { m -> viewing != null || m.players.none { it.accountId == account } }.take(4).forEach { m ->
            val who = m.players.map { it.accountId }.filter { it == account || it in circle }.sortedByDescending { it == account }
            OtherLiveCard(vm, m, who, names, mine, heroes, width)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            DlPeriod.entries.forEach { p -> FilterChip(p == period, { period = p }, label = { Text(p.title) }) }
            Box(Modifier.width(8.dp))
            DlMode.entries.forEach { m -> FilterChip(m == mode, { mode = m }, label = { Text(m.title) }) }
            TextButton(onClick = { reload++ }) { Text("Обновить") }
        }
        StatusMessage(status)
        val r = report ?: return@Column
        if (r.matches == 0) {
            EmptyHint("За этот период матчей нет. Если игрок играл — скорее всего, его профиль Steam закрыт.")
            return@Column
        }
        val wide = width != WidthClass.COMPACT
        val live = active.flatMap { m -> m.players.map { it.accountId } }.toSet()
        Summary(r, wide)
        SectionCard("Герои") { Heroes(vm, r, wide) }
        SideBySide(wide, { Players("Напарники", r.mates, live, vm) }, { Players("Соперники · винрейт против них", r.enemies, live, vm) })
        if (r.party.isNotEmpty()) Players("В группе", r.party, live, vm)
        SectionCard("Когда выигрывается") {
            WinColumns("Время суток", r.byHour, every = if (wide) 2 else 4)
            SideBySide(wide, { WinColumns("День недели", r.byWeekday) }, { WinColumns("Длительность матча", r.byLength) })
            if (r.byMonth.size > 1) WinColumns("Месяцы", r.byMonth.takeLast(if (wide) 14 else 6))
            EmptyHint("Высота — число матчей, цвет — винрейт: зелёный от 55%, красный ниже 45%.")
        }
        RankHistory(vm, r)
        r.best?.let { b -> SectionCard("Лучший матч") { MatchRow(vm, r, b, wide) } }
        SectionCard("Последние матчи") { Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { r.recent.forEach { MatchRow(vm, r, it, wide) } } }
        EmptyHint("Данные: deadlock-api.com")
    }
}

/** Два блока рядом на широком экране, друг под другом — на узком. */
@Composable
private fun SideBySide(wide: Boolean, a: @Composable () -> Unit, b: @Composable () -> Unit) {
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Box(Modifier.weight(1f)) { a() }; Box(Modifier.weight(1f)) { b() } }
    else { a(); b() }
}

// ---------------------------------------------------------------- Профиль

@Composable
private fun ProfileCard(vm: AppViewModel, report: DlReport?, isMe: Boolean, own: Boolean, account: Long?, onMyAccount: (Long) -> Unit) {
    var picker by remember { mutableStateOf(if (account == null) "me" else null) }
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (account != null) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    RemoteImage(vm, report?.avatar, null, Modifier.size(64.dp), CircleShape)
                    Column(Modifier.weight(1f)) {
                        Text(report?.name ?: "Аккаунт $account", style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Deadlock.rankName(report?.badge) ?: "Без ранга", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Deadlock.rankImage(report?.badge)?.let { RemoteImage(vm, it, Deadlock.rankName(report?.badge), Modifier.size(72.dp), contentScale = ContentScale.Fit) }
                }
                if (report != null && report.recent.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    // Последние 20 матчей: слева старые, справа свежие.
                    report.recent.take(20).reversed().forEach { m ->
                        Box(Modifier.weight(1f).height(if (m.win) 18.dp else 10.dp).background(if (m.win) DlWin else DlLoss, RoundedCornerShape(3.dp)))
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { vm.platform.openUrl(Deadlock.profileUrl(account)) }) { Text("Steam ↗") }
                    OutlinedButton(onClick = { picker = if (picker == "find") null else "find" }) { Text("Найти игрока") }
                    if (own) TextButton(onClick = { picker = if (picker == "me") null else "me" }) { Text("Сменить аккаунт") }
                    else if (!isMe) TextButton(onClick = { vm.nav.open(Entity.Deadlock) }) { Text("Мой профиль") }
                }
            }
            val mode = picker
            if (mode != null) PlayerPicker(vm, if (mode == "me") "Ваш ник, ссылка на профиль Steam или SteamID64" else "Ник, ссылка на профиль Steam или SteamID64") { id ->
                if (mode == "me") onMyAccount(id) else vm.nav.open(Entity.DeadlockPlayer(id))
                picker = null
            }
        }
    }
}

@Composable
private fun PlayerPicker(vm: AppViewModel, hint: String, onPick: (Long) -> Unit) {
    val scope = rememberCoroutineScope()
    var input by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<DlPlayer>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    fun go() {
        val q = input.trim().ifEmpty { return }
        val id = Deadlock.accountId(q)
        if (id != null) { onPick(id); return }
        scope.launch {
            error = null
            runCatching { withContext(Dispatchers.Default) { vm.graph.deadlock.search(q) } }.onSuccess { found = it }.onFailure { error = it.message }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            input, { input = it }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { go() }),
        )
        Button(onClick = { go() }) { Text("Найти") }
    }
    error?.let { StatusMessage("Ошибка: $it") }
    found?.let { list ->
        if (list.isEmpty()) EmptyHint("Никого не нашлось.")
        list.forEach { p ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { onPick(p.accountId) }.padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                RemoteImage(vm, p.avatar, null, Modifier.size(32.dp), CircleShape)
                Text(p.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${p.recentMatches} матч. за 30 дней", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ---------------------------------------------------------------- Итог и герои

@Composable
private fun Tile(value: String, label: String, modifier: Modifier, color: Color = Color.Unspecified) {
    Column(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Summary(r: DlReport, wide: Boolean) {
    val n = r.matches.toDouble()
    SectionCard("Итог") {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(pct(r.winrate), style = NumberStyle, color = wrColor(r.winrate, r.matches))
            Text("  винрейт · ${Fmt.plural(r.matches.toLong(), "матч", "матча", "матчей")}", Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        WinBar(r.winrate, Modifier.fillMaxWidth(), 12.dp)
        Row {
            Text("Победы: ${Fmt.grouped(r.wins.toLong())}", Modifier.weight(1f), color = DlWin, style = MaterialTheme.typography.labelLarge)
            Text("Поражения: ${Fmt.grouped((r.matches - r.wins).toLong())}", color = DlLoss, style = MaterialTheme.typography.labelLarge)
        }
        val streak = r.streakNow
        val tiles = listOf(
            Triple(one(r.kda), "KDA", Color.Unspecified),
            Triple("${one(r.kills / n)} / ${one(r.deaths / n)} / ${one(r.assists / n)}", "K / D / A за матч", Color.Unspecified),
            Triple(big(r.avgSoulsPerMin), "душ в минуту", Color.Unspecified),
            Triple(big(r.avgLastHits), "крипов за матч", Color.Unspecified),
            Triple(Fmt.hours(r.timeS * 1000), "в матчах", Color.Unspecified),
            Triple(dur(r.avgDurationS.toLong()), "средний матч", Color.Unspecified),
            Triple(
                if (streak >= 0) "$streak W" else "${abs(streak)} L", if (streak >= 0) "побед подряд сейчас" else "поражений подряд сейчас",
                if (streak >= 3) DlWin else if (streak <= -3) DlLoss else Color.Unspecified,
            ),
            Triple("${r.bestWinStreak} W / ${r.worstLossStreak} L", "рекордные серии", Color.Unspecified),
        )
        tiles.chunked(if (wide) 4 else 2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { row.forEach { (v, l, c) -> Tile(v, l, Modifier.weight(1f), c) } }
        }
        if (r.abandons > 0) EmptyHint("Покинуто матчей: ${r.abandons}")
    }
}

@Composable
private fun WinBar(winrate: Double, modifier: Modifier = Modifier, height: Dp = 6.dp) {
    Box(modifier.height(height).background(DlLoss.copy(alpha = 0.45f), RoundedCornerShape(height))) {
        Box(Modifier.fillMaxWidth(winrate.toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(DlWin, RoundedCornerShape(height)))
    }
}

@Composable
private fun Heroes(vm: AppViewModel, r: DlReport, wide: Boolean) {
    var all by rememberSaveable { mutableStateOf(false) }
    val slots = if (wide) 4 else 2
    val top = r.heroes.take(slots)
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        top.forEach { h ->
            Box(Modifier.weight(1f).height(200.dp).clip(RoundedCornerShape(14.dp))) {
                RemoteImage(vm, h.hero?.card ?: h.hero?.icon, h.hero?.name, Modifier.fillMaxSize())
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))))
                        .padding(start = 12.dp, end = 12.dp, top = 36.dp, bottom = 10.dp),
                ) {
                    Text(h.hero?.name ?: "#${h.heroId}", color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${pct(h.winrate)} · ${Fmt.plural(h.matches.toLong(), "матч", "матча", "матчей")}",
                        color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    )
                }
            }
        }
        repeat(slots - top.size) { Box(Modifier.weight(1f)) }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    @Composable
    fun head(t: String, m: Modifier, align: TextAlign = TextAlign.End) = Text(t, m, style = MaterialTheme.typography.labelMedium, color = muted, textAlign = align)
    Column {
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            head("Герой", Modifier.weight(1f), TextAlign.Start)
            head("Матчи", Modifier.width(52.dp))
            head("KDA", Modifier.width(44.dp))
            if (wide) {
                head("K / D / A", Modifier.width(130.dp))
                head("Душ/мин", Modifier.width(64.dp))
            }
            head("Винрейт", Modifier.width(if (wide) 150.dp else 60.dp))
        }
        (if (all) r.heroes else r.heroes.take(8)).forEach { HeroRow(vm, it, wide) }
    }
    if (r.heroes.size > 8) TextButton(onClick = { all = !all }) { Text(if (all) "Свернуть" else "Все герои · ${r.heroes.size}") }
}

@Composable
private fun HeroRow(vm: AppViewModel, h: HeroLine, wide: Boolean) {
    var open by remember(h.heroId) { mutableStateOf(false) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RemoteImage(vm, h.hero?.icon, h.hero?.name, Modifier.size(34.dp), RoundedCornerShape(8.dp))
                Text(h.hero?.name ?: "#${h.heroId}", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("${h.matches}", Modifier.width(52.dp), textAlign = TextAlign.End)
            Text(one(h.kda), Modifier.width(44.dp), textAlign = TextAlign.End)
            if (wide) {
                val n = h.matches.toDouble()
                Text("${one(h.kills / n)} / ${one(h.deaths / n)} / ${one(h.assists / n)}", Modifier.width(130.dp), textAlign = TextAlign.End, color = muted, maxLines = 1)
                Text(big(h.soulsPerMin), Modifier.width(64.dp), textAlign = TextAlign.End, color = muted)
                WinBar(h.winrate, Modifier.width(90.dp))
            }
            Text(pct(h.winrate), Modifier.width(if (wide) 50.dp else 60.dp), fontWeight = FontWeight.Bold, color = wrColor(h.winrate, h.matches), textAlign = TextAlign.End)
        }
        if (open) FlowRow(
            Modifier.padding(start = 44.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val d = h.detail
            val facts = listOf("в игре" to dur(h.timeS), "последний матч" to dayOf(vm, h.lastPlayedS * 1000)) + if (d == null) emptyList() else listOfNotNull(
                "урон/мин" to big(d.damagePerMin), "получено/мин" to big(d.damageTakenPerMin), "по объектам/мин" to big(d.objDamagePerMin),
                "точность" to pct(d.accuracy), "в голову" to pct(d.critRate), "крипов/мин" to one(d.lastHitsPerMin), "денаев за матч" to one(d.deniesPerMatch),
                ("MVP" to "${d.mvp} из ${d.mvpRated}").takeIf { d.mvpRated > 0 },
            )
            facts.forEach { (k, v) ->
                Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 5.dp)) {
                    Text(v, style = MaterialTheme.typography.labelLarge)
                    Text(k, style = MaterialTheme.typography.labelSmall, color = muted)
                }
            }
        }
    }
}

// ---------------------------------------------------------------- Игроки, время, ранг, матчи

@Composable
private fun Players(title: String, list: List<PlayerLine>, live: Set<Long>, vm: AppViewModel) {
    SectionCard(title) {
        if (list.isEmpty()) EmptyHint("Нет данных.")
        Column {
            list.forEach { p ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.nav.open(Entity.DeadlockPlayer(p.accountId)) }.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    RemoteImage(vm, p.avatar, null, Modifier.size(30.dp), CircleShape)
                    Column(Modifier.weight(1f)) {
                        Text(p.name ?: "#${p.accountId}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.accountId in live) Text("● в матче", color = DlLive, style = MaterialTheme.typography.labelSmall)
                    }
                    Text("${p.matches}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(pct(p.winrate), Modifier.width(46.dp), fontWeight = FontWeight.Bold, color = wrColor(p.winrate, p.matches), textAlign = TextAlign.End)
                    SteamLink(vm, p.accountId)
                }
            }
        }
    }
}

@Composable
internal fun SteamLink(vm: AppViewModel, accountId: Long) {
    Text(
        "Steam ↗", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { vm.platform.openUrl(Deadlock.profileUrl(accountId)) }.padding(6.dp),
    )
}

/** Столбики: высота — число матчей, цвет — винрейт. [every] — через сколько столбцов писать подпись (часы суток). */
@Composable
private fun WinColumns(title: String, list: List<Bucket>, every: Int = 1) {
    val maxN = list.maxOfOrNull { it.matches }?.coerceAtLeast(1) ?: 1
    var picked by remember(list) { mutableStateOf<Int?>(null) }
    var w by remember { mutableIntStateOf(0) }
    fun at(x: Float): Int? = if (w == 0) null else (x / (w.toFloat() / list.size)).toInt().takeIf { it in list.indices }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            picked?.let { list.getOrNull(it) }?.let { b ->
                Text(
                    "${b.label}${if (every > 1) ":00" else ""} · ${Fmt.plural(b.matches.toLong(), "матч", "матча", "матчей")}" + if (b.matches > 0) " · ${pct(b.winrate)}" else "",
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().height(96.dp).onSizeChanged { w = it.width }.hoverTap(list, { p -> picked = p?.let { at(it.x) } }, { p -> picked = at(p.x) }),
            horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom,
        ) {
            list.forEachIndexed { i, b ->
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.Bottom, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (list.size <= 8 && b.matches > 0) Text(pct(b.winrate), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    val c = wrColor(b.winrate, b.matches).takeIf { it != Color.Unspecified } ?: MaterialTheme.colorScheme.primary
                    val shown = if (b.matches == 0) MaterialTheme.colorScheme.surfaceContainerHighest else if (picked == null || picked == i) c else c.copy(alpha = 0.45f)
                    Box(Modifier.fillMaxWidth().height((2 + 74f * b.matches / maxN).dp).background(shown, RoundedCornerShape(4.dp)))
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            list.forEachIndexed { i, b ->
                Text(
                    if (i % every == 0) b.label else "", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false, overflow = TextOverflow.Visible,
                )
            }
        }
    }
}

@Composable
private fun RankHistory(vm: AppViewModel, r: DlReport) {
    // Только изменения значка: (время, значок, прежний значок).
    val changes = buildList {
        var prev: Int? = null
        r.rankHistory.forEach { (t, b) -> if (b != prev) { add(Triple(t, b, prev)); prev = b } }
    }
    if (changes.size < 2) return
    SectionCard("История ранга") {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            changes.takeLast(14).reversed().forEach { (t, b, prev) ->
                val up = prev?.let { b > it }
                Column(
                    Modifier.width(116.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp)).padding(8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    RemoteImage(vm, Deadlock.rankImage(b), null, Modifier.size(44.dp), contentScale = ContentScale.Fit)
                    Text(
                        when (up) { true -> "▲ "; false -> "▼ "; null -> "" } + (Deadlock.rankName(b) ?: "$b"), style = MaterialTheme.typography.labelMedium, maxLines = 1,
                        color = when (up) { true -> DlWin; false -> DlLoss; null -> Color.Unspecified },
                    )
                    Text(dayOf(vm, t * 1000), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun MatchRow(vm: AppViewModel, r: DlReport, m: DlMatch, wide: Boolean) {
    val hero = r.heroesById[m.heroId]
    val c = if (m.win) DlWin else DlLoss
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(c.copy(alpha = 0.10f))
            .clickable { vm.platform.openUrl("https://statlocker.gg/match/${m.id}") }.padding(end = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(Modifier.size(width = 4.dp, height = 48.dp).background(c))
        RemoteImage(vm, hero?.icon, hero?.name, Modifier.size(34.dp), RoundedCornerShape(8.dp))
        Column(Modifier.weight(1f)) {
            Text(hero?.name ?: "#${m.heroId}", fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${dayOf(vm, m.startS * 1000)}, ${timeOf(vm, m.startS * 1000)}" + if (m.ranked) " · рейтинг" else "",
                style = MaterialTheme.typography.bodySmall, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        if (wide) {
            Text("${Fmt.grouped(m.netWorth.toLong())} душ", Modifier.width(100.dp), color = muted, textAlign = TextAlign.End, maxLines = 1)
            Text(dur(m.durationS.toLong()), Modifier.width(80.dp), color = muted, textAlign = TextAlign.End, maxLines = 1)
        }
        Text("${m.kills} / ${m.deaths} / ${m.assists}", Modifier.width(96.dp), fontWeight = FontWeight.Medium, textAlign = TextAlign.End, maxLines = 1)
        Text(if (m.win) "Победа" else "Поражение", Modifier.width(88.dp), color = c, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End, maxLines = 1)
    }
}
