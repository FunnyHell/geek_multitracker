package app.yearbook.ui.screens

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
fun SettingsScreen(vm: AppViewModel) {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    fun run(block: suspend () -> String) { scope.launch { message = runCatching { block() }.getOrElse { "Ошибка: ${it.message}" } } }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 760.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Настройки", style = MaterialTheme.typography.headlineMedium)
        message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        SectionCard("Это устройство") {
            SettingField(vm, Settings.DEVICE_NAME, "Название (видно на других устройствах)")
        }

        SectionCard("Синхронизация") {
            var link by remember { mutableStateOf<String?>(null) }
            var peer by remember { mutableStateOf("") }
            EmptyHint("В локальной сети: покажите ссылку на одном устройстве и вставьте её на другом. Ссылка содержит одноразовый секрет — не пересылайте её посторонним.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

        SectionCard("Steam") {
            EmptyHint("SteamID64 — число из адреса профиля. Ключ Web API: steamcommunity.com/dev/apikey. Для точных сессий откройте «Игровую информацию» в приватности профиля.")
            SettingField(vm, Settings.STEAM_ID, "SteamID64")
            SecretField(vm, Settings.SECRET_STEAM_KEY, "Ключ Steam Web API")
        }

        SectionCard("Spotify") {
            EmptyHint("Создайте приложение на developer.spotify.com (нужен Premium), добавьте Redirect URI http://127.0.0.1:43123/callback/spotify (ПК) и yearbook://oauth/spotify (Android).")
            SettingField(vm, Settings.SPOTIFY_CLIENT_ID, "Client ID")
            Button(onClick = { run { vm.platform.login("spotify").getOrThrow(); vm.platform.reloadCollectors(); "Spotify подключён" } }) { Text("Войти в Spotify") }
        }

        SectionCard("MyAnimeList") {
            EmptyHint("Client ID: myanimelist.net/apiconfig, тип App Type — other, Redirect URI как у Spotify, но с /mal.")
            SettingField(vm, Settings.MAL_CLIENT_ID, "Client ID")
            Button(onClick = { run { vm.platform.login("mal").getOrThrow(); vm.platform.reloadCollectors(); "MyAnimeList подключён" } }) { Text("Войти в MyAnimeList") }
        }

        SectionCard("Метаданные игр") {
            EmptyHint("Жанры и обложки для игр вне Steam. IGDB — через приложение Twitch (dev.twitch.tv), RAWG — бесплатный ключ rawg.io/apidocs.")
            SettingField(vm, Settings.IGDB_CLIENT_ID, "IGDB Client ID")
            SecretField(vm, Settings.SECRET_IGDB, "IGDB Client Secret")
            SecretField(vm, Settings.SECRET_RAWG, "RAWG API key")
        }

        if (!vm.platform.isDesktop) TrackedAppsCard(vm) else RulesCard(vm)

        CollectorStatusCard(vm)
    }
}

@Composable
private fun TrackedAppsCard(vm: AppViewModel) {
    val tracked by vm.trackedApps.collectAsState()
    var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
    LaunchedEffect(Unit) { vm.refreshTrackedApps(); apps = vm.platform.installedApps() }
    SectionCard("Мобильные игры и читалки") {
        EmptyHint("Время в отмеченных приложениях берётся из системной статистики использования. Игры попадают в «Игры».")
        if (!vm.platform.hasUsageAccess) Button(onClick = vm.platform::requestUsageAccess) { Text("Выдать доступ к статистике") }
        apps.sortedWith(compareByDescending<InstalledApp> { it.packageName in tracked }.thenByDescending { it.isGame }.thenBy { it.label })
            .take(60).forEach { a ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = a.packageName in tracked, onCheckedChange = { vm.setTracked(a, it) })
                    Text(a.label + if (a.isGame) " · игра" else "", modifier = Modifier.weight(1f))
                }
            }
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

@Composable
private fun CollectorStatusCard(vm: AppViewModel) {
    val status by vm.platform.collectorStatus.collectAsState()
    SectionCard("Источники данных") {
        if (status.isEmpty()) EmptyHint("Коллекторы не запущены.")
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
