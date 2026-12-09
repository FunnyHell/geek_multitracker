package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import app.yearbook.ui.AppIcons
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.TopActions
import app.yearbook.ui.theme.Palette
import app.yearbook.ui.theme.ThemeMode
import app.yearbook.ui.theme.paletteScheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.Switch
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.clickable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.yearbook.Settings
import app.yearbook.domain.GameMatchKind
import app.yearbook.ui.InstalledApp
import app.yearbook.sync.RelayConfig
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.SectionCard
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    fun run(block: suspend () -> String) {
        scope.launch {
            message = "…"
            message = runCatching { block() }.getOrElse { "Ошибка: ${it.message}" }
            vm.refreshConnections()
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) IconButton(onClick = onBack) { Icon(AppIcons.Back, "Назад") }
            Text("Настройки", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            TopActions(showSettings = false)
        }
        StatusMessage(message)

        ConnectionsCard(vm)
        AppearanceCard(vm)
        StartupCard(vm)
        SectionsCard(vm)
        DataCard(vm)

        SectionCard("Это устройство") {
            SettingField(vm, Settings.DEVICE_NAME, "Название (видно на других устройствах)")
        }

        SectionCard("Синхронизация") {
            var link by remember { mutableStateOf<String?>(null) }
            var peer by remember { mutableStateOf("") }
            EmptyHint("В локальной сети: покажите ссылку на одном устройстве и вставьте её на другом. Ссылка содержит одноразовый секрет — не пересылайте её посторонним.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { run { link = vm.platform.pairingLink(); if (link == null) "Сервер синхронизации не запущен" else "Ссылка готова" } }) { Text("Показать ссылку") }
                Button(onClick = { run { vm.platform.syncNow() } }) { Text("Синхронизировать") }
            }
            link?.let { l ->
                SelectionContainer { Text(l, style = MaterialTheme.typography.bodySmall) }
                TextButton(onClick = { vm.platform.copyToClipboard(l); message = "Скопировано" }) { Text("Копировать") }
            }
            OutlinedTextField(peer, { peer = it }, label = { Text("Ссылка другого устройства") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            Button(enabled = peer.startsWith("yearbook://pair"), onClick = { run { vm.platform.pairWith(peer.trim()).getOrThrow() } }) { Text("Сопрячь") }

            Text("Через интернет (self-hosted relay)", style = MaterialTheme.typography.titleSmall)
            var relayUrl by remember { mutableStateOf("") }
            val current = vm.setting(Settings.RELAY_URI)
            if (current != null) {
                EmptyHint("Relay подключён. Ссылка для других устройств:")
                SelectionContainer { Text(current, style = MaterialTheme.typography.bodySmall) }
                Row { TextButton(onClick = { vm.platform.copyToClipboard(current) }) { Text("Копировать") }
                    TextButton(onClick = { vm.saveSetting(Settings.RELAY_URI, null) }) { Text("Отключить") } }
            } else {
                OutlinedTextField(relayUrl, { relayUrl = it }, label = { Text("Адрес relay (https://…) или ссылка yearbook://relay…") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Button(enabled = relayUrl.isNotBlank(), onClick = {
                    val uri = RelayConfig.parse(relayUrl.trim())?.toUri() ?: RelayConfig.generate(relayUrl.trim()).toUri()
                    vm.saveSetting(Settings.RELAY_URI, uri)
                    message = "Relay сохранён"
                }) { Text("Подключить") }
            }
        }

        SteamCard(vm)
        SpotifyCard(vm)
        MalCard(vm)
        MetadataCard(vm, secretField = { k, l -> SecretField(vm, k, l) }, settingField = { k, l -> SettingField(vm, k, l) })
        TmdbCard(vm, secretField = { k, l -> SecretField(vm, k, l) })

        AppsCard(vm)
        if (vm.platform.isDesktop) {
            var advanced by remember { mutableStateOf(false) }
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Скрыть дополнительное" else "Дополнительно: свои правила распознавания (эмуляторы)") }
            if (advanced) RulesCard(vm)
        }

        CollectorStatusCard(vm)
    }
}

/** Автозапуск, что делает крестик окна, уведомления о трее и новых программах. */
@Composable
private fun SectionsCard(vm: AppViewModel) {
    val gacha by vm.gachaEnabled.collectAsState()
    SectionCard("Дополнительные разделы") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Крутки HoYoverse")
                EmptyHint("История молитв/прыжков/сигналов Genshin, Star Rail и ZZZ: пити, 50/50, гаранты.")
            }
            Switch(gacha, { vm.setGachaEnabled(it) })
        }
    }
}

@Composable
private fun StartupCard(vm: AppViewModel) {
    var autostart by remember { mutableStateOf(vm.setting(Settings.AUTOSTART)?.toBooleanStrictOrNull() ?: true) }
    var closeAction by remember { mutableStateOf(vm.setting(Settings.CLOSE_ACTION) ?: "tray") }
    var notifyTray by remember { mutableStateOf(vm.setting(Settings.NOTIFY_ON_TRAY)?.toBooleanStrictOrNull() ?: true) }
    var notifyApps by remember { mutableStateOf(vm.setting(Settings.NOTIFY_NEW_APPS)?.toBooleanStrictOrNull() ?: true) }
    val tray = vm.platform.hasTray
    SectionCard(if (tray) "Запуск и закрытие" else "Уведомления") {
        @Composable
        fun toggle(text: String, hint: String?, value: Boolean, onChange: (Boolean) -> Unit) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(text, style = MaterialTheme.typography.bodyLarge)
                    hint?.let { EmptyHint(it) }
                }
                Switch(value, onChange)
            }
        }
        if (tray) {
            toggle("Запускать вместе с системой", "В трее, без окна: отслеживание игр и музыки идёт сразу после входа в Windows.", autostart) {
                autostart = it; vm.setAutostart(it)
            }
            Text("При закрытии окна", style = MaterialTheme.typography.titleSmall)
            listOf(
                "tray" to "Свернуть в трей — сбор данных продолжается",
                "exit" to "Выйти полностью — отслеживание остановится",
            ).forEach { (v, label) ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().clickable { closeAction = v; vm.saveSetting(Settings.CLOSE_ACTION, v) }) {
                    RadioButton(closeAction == v, { closeAction = v; vm.saveSetting(Settings.CLOSE_ACTION, v) })
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (closeAction == "tray") toggle("Напоминать, что Yearbook остался в трее", null, notifyTray) {
                notifyTray = it; vm.saveSetting(Settings.NOTIFY_ON_TRAY, it.toString())
            }
        }
        toggle(
            "Сообщать о новых программах",
            "Установили игру или читалку — Yearbook предложит её отслеживать.",
            notifyApps,
        ) { notifyApps = it; vm.saveSetting(Settings.NOTIFY_NEW_APPS, it.toString()) }
    }
}

@Composable
private fun RulesCard(vm: AppViewModel) {
    val rules by vm.rules.collectAsState()
    LaunchedEffect(Unit) { vm.refreshRules() }
    var kind by remember { mutableStateOf(GameMatchKind.PROCESS_NAME) }
    var pattern by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var titleRegex by remember { mutableStateOf("") }
    var ignore by remember { mutableStateOf(false) }
    SectionCard("Правила распознавания игр") {
        EmptyHint("Свои правила важнее встроенных пресетов. Для эмуляторов: «Заголовок окна» и регулярка с группой — например ^Dolphin.*\\| (.+)$")
        rules.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${kindName(r.kind)}: ${r.pattern} → ${if (r.isIgnore) "не учитывать" else r.title ?: r.titleRegex ?: "название из заголовка"}",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { vm.deleteRule(r.id) }) { Text("Удалить") }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(GameMatchKind.PROCESS_NAME, GameMatchKind.PROCESS_PATH_GLOB, GameMatchKind.WINDOW_TITLE_REGEX).forEach { k ->
                FilterChip(k == kind, { kind = k }, label = { Text(kindName(k)) })
            }
        }
        OutlinedTextField(pattern, { pattern = it }, label = { Text(when (kind) {
            GameMatchKind.PROCESS_NAME -> "Имя процесса (Game.exe)"
            GameMatchKind.PROCESS_PATH_GLOB -> "Путь (D:/Games/**/Game.exe)"
            else -> "Регулярка заголовка окна"
        }) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        OutlinedTextField(title, { title = it }, label = { Text("Название игры (пусто — из заголовка)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        if (kind != GameMatchKind.WINDOW_TITLE_REGEX) {
            OutlinedTextField(titleRegex, { titleRegex = it }, label = { Text("Регулярка названия по заголовку (необязательно)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(ignore, { ignore = it })
            Text("Исключение — никогда не считать игрой", modifier = Modifier.weight(1f))
            Button(enabled = pattern.isNotBlank() && runCatching { if (kind == GameMatchKind.WINDOW_TITLE_REGEX) Regex(pattern) }.isSuccess, onClick = {
                vm.addRule(kind, pattern, title, titleRegex, ignore)
                pattern = ""; title = ""; titleRegex = ""; ignore = false
            }) { Text("Добавить") }
        }
    }
}

private fun kindName(k: GameMatchKind) = when (k) {
    GameMatchKind.PROCESS_NAME -> "Процесс"
    GameMatchKind.PROCESS_PATH_GLOB -> "Путь"
    GameMatchKind.WINDOW_TITLE_REGEX -> "Заголовок окна"
    GameMatchKind.ANDROID_PACKAGE -> "Пакет Android"
}

/** Что подключено — видно сразу, без чтения технического статуса коллекторов. */
@Composable
private fun ConnectionsCard(vm: AppViewModel) {
    val list by vm.connections.collectAsState()
    LaunchedEffect(Unit) { vm.refreshConnections() }
    SectionCard("Подключения") {
        list.forEach { c ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(10.dp).clip(CircleShape)
                        .background(if (c.ok) Color(0xFF3DDC97) else MaterialTheme.colorScheme.outline),
                )
                Spacer(Modifier.width(10.dp))
                Text(c.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.width(140.dp))
                Text(c.text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun AppearanceCard(vm: AppViewModel) {
    val mode by vm.themeMode.collectAsState()
    val palette by vm.palette.collectAsState()
    SectionCard("Оформление") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ThemeMode.entries.forEach { m -> FilterChip(selected = m == mode, onClick = { vm.setThemeMode(m) }, label = { Text(m.title) }) }
        }
        Text("Палитра", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Palette.entries.filter { it != Palette.DYNAMIC || vm.platform.supportsDynamicColors }.forEach { p ->
                FilterChip(
                    selected = p == palette, onClick = { vm.setPalette(p) }, label = { Text(p.title) },
                    leadingIcon = {
                        val dot = if (p == Palette.DYNAMIC) MaterialTheme.colorScheme.primary else paletteScheme(p, mode == ThemeMode.DARK).primary
                        Box(Modifier.size(12.dp).clip(CircleShape).background(dot))
                    },
                )
            }
        }
        if (vm.platform.supportsDynamicColors) EmptyHint("«Цвета системы» берут оттенок из обоев телефона (Material You).")
    }
}

@Composable
private fun CollectorStatusCard(vm: AppViewModel) {
    val status by vm.platform.collectorStatus.collectAsState()
    if (status.isEmpty()) return
    SectionCard("Сборщики данных (подробно)") {
        status.values.sortedBy { it.id }.forEach { s ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(s.id, modifier = Modifier.weight(1f))
                Text(
                    when {
                        s.needsAuth -> "нужен вход"
                        s.lastError != null -> "ошибка: ${s.lastError}"
                        s.skippedByLease -> "опрашивает другое устройство"
                        s.lastSuccessAt != null -> "работает"
                        else -> "ожидание"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (s.lastError != null || s.needsAuth) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun SettingField(vm: AppViewModel, key: String, label: String) {
    var value by remember(key) { mutableStateOf(vm.setting(key).orEmpty()) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value, { value = it }, label = { Text(label) }, singleLine = true, modifier = Modifier.weight(1f))
        TextButton(onClick = { vm.saveSetting(key, value); vm.platform.reloadCollectors() }) { Text("Сохранить") }
    }
}

@Composable
private fun SecretField(vm: AppViewModel, key: String, label: String) {
    var value by remember(key) { mutableStateOf("") }
    val stored = remember(key) { vm.hasSecret(key) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value, { value = it }, label = { Text(if (stored) "$label (сохранён)" else label) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.weight(1f),
        )
        TextButton(enabled = value.isNotBlank(), onClick = { vm.saveSecret(key, value); value = "" }) { Text("Сохранить") }
    }
}
