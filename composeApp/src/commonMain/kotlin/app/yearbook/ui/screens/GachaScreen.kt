package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.yearbook.collector.hoyo.Banner
import app.yearbook.collector.hoyo.BannerStats
import app.yearbook.collector.hoyo.GachaService
import app.yearbook.collector.hoyo.HoyoGame
import app.yearbook.collector.hoyo.HoyoLab
import app.yearbook.collector.hoyo.HoyoRecord
import app.yearbook.collector.hoyo.ImportResult
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import app.yearbook.core.Calendar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val Gold = Color(0xFFE8B04A)
private val Purple = Color(0xFFA77BF3)

/** Короткие команды PowerShell для другого ПК: то же, что tools/hoyo-gacha-url.ps1 (§ вместо знака доллара). */
private val PS_HOYO = (
    "§l=gci \"§env:USERPROFILE\\AppData\\LocalLow\" -r -include output_log.txt,Player.log -ea 0|?{§_.DirectoryName -match 'Genshin|Star Rail|Zenless|miHoYo|Cognosphere'};" +
        "§u=foreach(§f in §l){§m=[regex]::Match((gc -raw §f.FullName),'([A-Za-z]:[\\\\/][^\\r\\n:]*?_Data)[\\\\/]');if(§m.Success){" +
        "gci (Join-Path §m.Groups[1].Value 'webCaches') -r -filter data_2 -ea 0|sort LastWriteTime|%{§t=\"§env:TEMP\\yb2\";cp §_.FullName §t -force;" +
        "[regex]::Matches([IO.File]::ReadAllText(§t),'https://[^\\s\\x00\"]+?/getGachaLog\\w*\\?[^\\s\\x00\"]+')|%{§_.Value}|?{§_ -match 'authkey='}}}};" +
        "if(§u){@(§u)[-1]|scb;'OK: ссылка в буфере обмена'}else{'Не найдено: откройте историю круток в игре'}"
    ).replace('§', '$')

/** Client.log Wuthering Waves закодирован (HoyoGame.decodeWuwaLog): ищем закодированное начало ссылки и раскодируем только её. */
private val PS_WUWA = (
    "§d=gp 'HKLM:\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*','HKLM:\\SOFTWARE\\WOW6432Node\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\*' -ea 0|" +
        "?{§_.DisplayName -like '*Wuthering Waves*'}|%{§_.InstallLocation;§_.InstallPath}|?{§_};" +
        "§e=[Text.Encoding]::GetEncoding(28591);§p=-join('https://aki-gm-resources'.ToCharArray()|%{[char]([int]§_ -bxor §(if([int]§_%2){0xEF}else{0xA5}))});§u='';" +
        "if(§d){foreach(§f in gci §d -r -filter Client*.log -ea 0|sort LastWriteTime -desc){§t=\"§env:TEMP\\yb2\";cp §f.FullName §t -force;§s=§e.GetString([IO.File]::ReadAllBytes(§t));" +
        "§i=§s.LastIndexOf(§p,[StringComparison]::Ordinal);if(§i -ge 0){§x=-join(§s.Substring(§i,[Math]::Min(900,§s.Length-§i)).ToCharArray()|" +
        "%{[char]([int]§_ -bxor §(if([int]§_%2){0xA5}else{0xEF}))});§u=[regex]::Match(§x,'^[^\\s\"]+').Value;break}}};" +
        "if(§u){§u|scb;'OK: ссылка в буфере обмена'}else{'Не найдено: откройте историю созывов в игре'}"
    ).replace('§', '$')

@Composable
fun GachaScreen(vm: AppViewModel, width: WidthClass) {
    val scope = rememberCoroutineScope()
    val version by vm.dataVersion.collectAsState()
    var games by remember { mutableStateOf<List<HoyoGame>>(emptyList()) }
    var game by rememberSaveable { mutableStateOf<HoyoGame?>(null) }
    var stats by remember { mutableStateOf<List<BannerStats>>(emptyList()) }
    LaunchedEffect(version) {
        games = withContext(Dispatchers.Default) { vm.graph.gacha.games() }
        if (game == null || (game !in games && game?.manual != true)) game = games.firstOrNull()
    }
    LaunchedEffect(game, version) { stats = game?.let { g -> withContext(Dispatchers.Default) { vm.graph.gacha.stats(g) } }.orEmpty() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ImportCard(vm)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            // Игры с ручным вводом видны и пустыми: иначе первую крутку внести негде.
            (games + HoyoGame.entries.filter { it.manual && it !in games }).forEach { g -> FilterChip(g == game, { game = g }, label = { Text(g.title) }) }
        }
        val g = game
        if (g?.manual == true) ManualCard(vm, g)
        if (g != null) {
            val total = stats.sumOf { it.total }
            Column {
                Text(Fmt.grouped(total.toLong()), style = app.yearbook.ui.theme.NumberStyle)
                Text(
                    "круток · ≈${Fmt.grouped(total * 160L)} ${g.currency}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val columns = if (width == WidthClass.COMPACT) 1 else 2
            stats.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { s -> Column(Modifier.weight(1f)) { BannerCard(vm, g, s) } }
                    repeat(columns - row.size) { Column(Modifier.weight(1f)) {} }
                }
            }
        }
        if (games.any { it != HoyoGame.WUWA && !it.manual } || vm.graph.hoyolab.configured) HoyoLabCard(vm)
    }
}

@Composable
private fun ImportCard(vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var manual by remember { mutableStateOf(!vm.platform.isDesktop) }
    fun imported(r: ImportResult) = "${r.game.title}: " + if (r.added > 0) "+${r.added}" else "новых нет"
    suspend fun import(link: String): String =
        runCatching { vm.graph.gacha.import(link) { status = it } }.fold(::imported) { "Ошибка: ${it.message}" }
    fun launch(block: suspend () -> String) {
        busy = true
        scope.launch { status = block(); busy = false }
    }
    SectionCard("Импорт") {
        EmptyHint("Откройте историю круток в игре, затем нажмите «Импортировать».")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (vm.platform.isDesktop) Button(enabled = !busy, onClick = {
                launch {
                    val found = vm.platform.findGachaUrls()
                    // Каждая игра — отдельно: просроченная ссылка одной не мешает остальным.
                    if (found.isEmpty()) "Ошибка: игры с крутками не найдены на этом ПК"
                    else found.map { (g, link) ->
                        link.mapCatching { vm.graph.gacha.import(it) { s -> status = s } }
                            .fold({ true to imported(it) }, { false to "${g.title}: ${it.message}" })
                    }.let { r -> (if (r.any { it.first }) "" else "Ошибка: ") + r.joinToString("\n") { it.second } }
                }
            }) { Text("Импортировать") }
            TextButton(onClick = { manual = !manual }) { Text(if (manual) "Скрыть" else "С другого ПК") }
        }
        if (manual) {
            EmptyHint("На ПК с игрой вставьте команду в PowerShell — она скопирует ссылку, вставьте её сюда.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { vm.platform.copyToClipboard(PS_HOYO); status = "Команда скопирована" }) { Text("Команда: HoYoverse") }
                OutlinedButton(onClick = { vm.platform.copyToClipboard(PS_WUWA); status = "Команда скопирована" }) { Text("Команда: Wuthering Waves") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("https://…") })
                Button(enabled = !busy && url.isNotBlank(), onClick = { launch { import(url) } }) { Text("Импорт") }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(status)
    }
}

/** Ручной ввод: сколько круток сделано и кто выпал на последней. */
@Composable
private fun ManualCard(vm: AppViewModel, game: HoyoGame) {
    var banner by rememberSaveable(game) { mutableStateOf(Banner.CHARACTER) }
    var count by rememberSaveable(game) { mutableStateOf("10") }
    var five by rememberSaveable(game) { mutableStateOf("") }
    var lost by rememberSaveable(game) { mutableStateOf(false) }
    var status by remember(game) { mutableStateOf<String?>(null) }
    val n = count.toIntOrNull()?.takeIf { it in 1..GachaService.MANUAL_MAX }
    SectionCard("Внести крутки") {
        EmptyHint("Ссылка на историю ${game.title} одноразовая, её тратит сама игра, поэтому крутки вносятся вручную. Если выпало 5★, считайте крутки до неё включительно, остаток десятки внесите отдельно.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            game.banners.forEach { (_, b) -> FilterChip(b == banner, { banner = b }, label = { Text(game.bannerTitle(b)) }) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            OutlinedTextField(count, { v -> count = v.filter(Char::isDigit).take(4) }, label = { Text("Круток") }, singleLine = true, isError = n == null, modifier = Modifier.width(120.dp))
            OutlinedTextField(five, { five = it }, label = { Text("5★ на последней, если выпала") }, singleLine = true, modifier = Modifier.widthIn(max = 320.dp))
        }
        if (banner == Banner.CHARACTER && five.isNotBlank()) FilterChip(lost, { lost = !lost }, label = { Text("Не тот персонаж: 50/50 проигран") })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = n != null, onClick = {
                val (b, c, f) = Triple(banner, n!!, five.trim().ifEmpty { null })
                val l = lost && f != null && b == Banner.CHARACTER
                vm.addPulls(game, b, c, f, l)
                status = "Добавлено: ${Fmt.plural(c.toLong(), "крутка", "крутки", "круток")}" + (f?.let { ", 5★ $it" } ?: "")
                five = ""; lost = false
            }) { Text("Добавить") }
            TextButton(onClick = { val b = banner; vm.undoPulls(game, b); status = "Последний ввод на этом баннере отменён" }) { Text("Отменить последний ввод") }
        }
        StatusMessage(status)
    }
}

@Composable
private fun BannerCard(vm: AppViewModel, game: HoyoGame, s: BannerStats) {
    SectionCard(game.bannerTitle(s.banner)) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text("${s.pity}", style = MaterialTheme.typography.headlineMedium, color = Gold)
                Text("пити из ${game.hardPity(s.banner)}", style = MaterialTheme.typography.bodySmall)
            }
            if (!game.manual) Column {
                Text("${s.pity4}", style = MaterialTheme.typography.headlineMedium, color = Purple)
                Text("до 4★ (из 10)", style = MaterialTheme.typography.bodySmall)
            }
            Column {
                Text(Fmt.grouped(s.total.toLong()), style = MaterialTheme.typography.headlineMedium)
                Text("всего", style = MaterialTheme.typography.bodySmall)
            }
        }
        LinearProgressIndicator({ s.pity.toFloat() / game.hardPity(s.banner) }, Modifier.fillMaxWidth(), color = Gold)
        Facts(
            listOfNotNull(
                "${if (game == HoyoGame.ZZZ) "S" else "5★"} получено" to "${s.fiveStars.size}",
                s.averagePity?.let { "Средний пити" to "${(it * 10).toInt() / 10.0}" },
                ("${if (game == HoyoGame.ZZZ) "A" else "4★"} получено" to "${s.fourStars}").takeIf { !game.manual },
                (s.won5050 + s.lost5050).takeIf { it > 0 }?.let {
                    "50/50" to "выиграно ${s.won5050} из $it (${s.won5050 * 100 / it}%)"
                },
                ("Следующий" to "гарантирован").takeIf { s.nextGuaranteed },
            ),
        )
        s.fiveStars.take(12).forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
                Text(f.name, modifier = Modifier.weight(1f), fontWeight = FontWeight.Medium, color = if (f.lost == true) MaterialTheme.colorScheme.onSurfaceVariant else Gold)
                Text(
                    when {
                        f.lost == true -> "проигрыш 50/50 · "
                        f.guaranteed -> "гарант · "
                        else -> ""
                    } + "${f.pity} · " + Fmt.date(Calendar.localDate(f.at, vm.graph.clock.utcOffsetMinutes(f.at))),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (f.pity >= game.hardPity(s.banner) * 5 / 6) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun HoyoLabCard(vm: AppViewModel) {
    var open by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf<List<HoyoRecord>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        if (version > 0) kotlinx.coroutines.delay(500) // сохранение cookie идёт в фоне
        if (vm.graph.hoyolab.configured) runCatching { vm.graph.hoyolab.records() }.onSuccess { records = it; error = null }.onFailure { error = it.message }
    }
    SectionCard("HoYoLAB") {
        if (!vm.graph.hoyolab.configured) EmptyHint("Дни активности, достижения и уровень по играм HoYoverse.")
        records?.forEach { r ->
            Text("${r.game} · ${r.nickname} · ур. ${r.level} · ${r.region}", style = MaterialTheme.typography.titleSmall)
            Facts(r.stats)
        }
        error?.let { StatusMessage("Ошибка: $it") }
        if (!open) {
            TextButton(onClick = { open = true }) { Text(if (vm.graph.hoyolab.configured) "Обновить cookie" else "Подключить") }
            return@SectionCard
        }
        Step(1, "Войдите на hoyolab.com в браузере")
        Step(2, "F12 → вкладка Application (Chrome/Edge) или Storage (Firefox) → Cookies → https://www.hoyolab.com")
        Step(3, "Скопируйте значения ltoken_v2 и ltuid_v2 и вставьте ниже")
        EmptyHint("Cookie дают доступ к аккаунту — никому их не пересылайте. Здесь они лежат в защищённом хранилище.")
        var token by remember { mutableStateOf("") }
        var uid by remember { mutableStateOf("") }
        OutlinedTextField(token, { token = it }, label = { Text("ltoken_v2") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(uid, { uid = it }, label = { Text("ltuid_v2") }, singleLine = true, modifier = Modifier.widthIn(max = 320.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = token.isNotBlank() && uid.isNotBlank(), onClick = {
                vm.saveSecret(HoyoLab.LTOKEN, token); vm.saveSecret(HoyoLab.LTUID, uid)
                open = false; version++
            }) { Text("Сохранить") }
            if (vm.graph.hoyolab.configured) OutlinedButton(onClick = {
                vm.saveSecret(HoyoLab.LTOKEN, null); vm.saveSecret(HoyoLab.LTUID, null); records = null; open = false
            }) { Text("Удалить cookie") }
        }
    }
}
