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
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.yearbook.collector.hoyo.BannerStats
import app.yearbook.collector.hoyo.HoyoGame
import app.yearbook.collector.hoyo.HoyoLab
import app.yearbook.collector.hoyo.HoyoRecord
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

/** Короткая команда PowerShell для друзей без репозитория: то же, что tools/hoyo-gacha-url.ps1. */
private const val PS_COMMAND =
    "\$l=gci \"\$env:USERPROFILE\\AppData\\LocalLow\" -r -include output_log.txt,Player.log -ea 0|?{\$_.DirectoryName -match 'Genshin|Star Rail|Zenless|miHoYo|Cognosphere'};" +
        "\$u=foreach(\$f in \$l){\$m=[regex]::Match((gc -raw \$f.FullName),'([A-Za-z]:[\\\\/][^\\r\\n:]*?_Data)[\\\\/]');if(\$m.Success){" +
        "gci (Join-Path \$m.Groups[1].Value 'webCaches') -r -filter data_2 -ea 0|sort LastWriteTime|%{\$t=\"\$env:TEMP\\yb2\";cp \$_.FullName \$t -force;" +
        "[regex]::Matches([IO.File]::ReadAllText(\$t),'https://[^\\s\\x00\"]+?/getGachaLog\\?[^\\s\\x00\"]+')|%{\$_.Value}|?{\$_ -match 'authkey='}}}};" +
        "if(\$u){\$u[-1]|scb;'OK: ссылка в буфере обмена'}else{'Не найдено: откройте историю круток в игре'}"

@Composable
fun GachaScreen(vm: AppViewModel, width: WidthClass) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var games by remember { mutableStateOf<List<HoyoGame>>(emptyList()) }
    var game by rememberSaveable { mutableStateOf<HoyoGame?>(null) }
    var stats by remember { mutableStateOf<List<BannerStats>>(emptyList()) }
    LaunchedEffect(version) {
        games = withContext(Dispatchers.Default) { vm.graph.gacha.games() }
        if (game == null || game !in games) game = games.firstOrNull()
    }
    LaunchedEffect(game, version) { stats = game?.let { g -> withContext(Dispatchers.Default) { vm.graph.gacha.stats(g) } }.orEmpty() }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ImportCard(vm) { version++ }
        if (games.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            games.forEach { g -> FilterChip(g == game, { game = g }, label = { Text(g.title) }) }
        }
        val g = game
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
        HoyoLabCard(vm)
    }
}

@Composable
private fun ImportCard(vm: AppViewModel, onImported: () -> Unit) {
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    fun run(link: String) {
        busy = true
        scope.launch {
            status = runCatching { vm.graph.gacha.import(link) { status = it } }
                .fold({ "${it.game.title}, UID ${it.uid}: новых круток ${it.added}" }, { "Ошибка: ${it.message}" })
            busy = false
            onImported()
        }
    }
    SectionCard("Импорт истории круток") {
        EmptyHint("Поддерживаются: " + HoyoGame.entries.joinToString(", ") { it.title } + ". " + HoyoGame.UNSUPPORTED)
        EmptyHint("Откройте в игре историю круток — после этого ссылка на неё действует около суток. HoYoverse отдаёт только последние 6 месяцев, поэтому импортируйте хотя бы раз в полгода: старое сохраняется здесь.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (vm.platform.isDesktop) Button(enabled = !busy, onClick = {
                scope.launch {
                    val found = vm.platform.findGachaUrl()
                    if (found == null) status = "Ссылка не найдена: откройте историю круток в игре на этом ПК и нажмите ещё раз." else run(found)
                }
            }) { Text("Найти на этом ПК и импортировать") }
            TextButton(onClick = { help = !help }) { Text(if (help) "Скрыть инструкцию" else "Другой ПК / телефон") }
        }
        if (help) {
            Step(1, "На ПК с игрой откройте историю круток в игре")
            Step(2, "Откройте PowerShell (Win+X → Терминал) и вставьте команду — она найдёт ссылку в кэше игры и положит в буфер")
            SelectionContainer { Text(PS_COMMAND, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = { vm.platform.copyToClipboard(PS_COMMAND); status = "Команда скопирована" }) { Text("Скопировать команду") }
            EmptyHint("Команда только читает файлы игры на этом ПК и ничего не скачивает. Полная версия с комментариями — tools/hoyo-gacha-url.ps1.")
            Step(3, "Вставьте ссылку сюда. Android: ссылка из игры есть только в её внутреннем браузере — проще взять с ПК.")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(url, { url = it }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("https://…getGachaLog?…authkey=…") })
            Button(enabled = !busy && url.isNotBlank(), onClick = { run(url) }) { Text("Импорт") }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(status)
    }
}

@Composable
private fun BannerCard(vm: AppViewModel, game: HoyoGame, s: BannerStats) {
    SectionCard(s.banner.title) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column {
                Text("${s.pity}", style = MaterialTheme.typography.headlineMedium, color = Gold)
                Text("пити из ${s.banner.hardPity}", style = MaterialTheme.typography.bodySmall)
            }
            Column {
                Text("${s.pity4}", style = MaterialTheme.typography.headlineMedium, color = Purple)
                Text("до 4★ (из 10)", style = MaterialTheme.typography.bodySmall)
            }
            Column {
                Text(Fmt.grouped(s.total.toLong()), style = MaterialTheme.typography.headlineMedium)
                Text("всего", style = MaterialTheme.typography.bodySmall)
            }
        }
        LinearProgressIndicator({ s.pity.toFloat() / s.banner.hardPity }, Modifier.fillMaxWidth(), color = Gold)
        Facts(
            listOfNotNull(
                "${if (game == HoyoGame.ZZZ) "S" else "5★"} получено" to "${s.fiveStars.size}",
                s.averagePity?.let { "Средний пити" to "${(it * 10).toInt() / 10.0}" },
                "${if (game == HoyoGame.ZZZ) "A" else "4★"} получено" to "${s.fourStars}",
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
                    color = if (f.pity >= 75) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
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
    SectionCard("HoYoLAB (необязательно)") {
        EmptyHint("Дни активности, достижения, сундуки и уровень по всем играм. Часов в игре HoYoverse нигде не отдаёт — время считает трекер процессов.")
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
        EmptyHint("Эти cookie дают доступ к вашему аккаунту HoYoLAB: храните их только здесь (они сохраняются в защищённом хранилище системы) и никому не пересылайте. Выход из аккаунта на сайте делает их недействительными.")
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
