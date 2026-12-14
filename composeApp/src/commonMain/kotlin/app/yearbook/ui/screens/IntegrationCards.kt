package app.yearbook.ui.screens

import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import app.yearbook.BuiltInKeys
import app.yearbook.Settings
import app.yearbook.account.ConnectionSync
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.SectionCard
import kotlinx.coroutines.launch

/** Redirect URI, которые нужно один раз вписать в приложение у Spotify/MAL: ПК и Android. */
private fun redirects(provider: String) = listOf(
    "http://127.0.0.1:43123/callback/$provider",
    "yearbook://oauth/$provider",
)

/** Сообщение карточки: результат действия показывается рядом с кнопкой, а не вверху длинного экрана. */
@Composable
private fun rememberRunner(): Pair<String?, (suspend () -> String) -> Unit> {
    val scope = rememberCoroutineScope()
    var message by remember { mutableStateOf<String?>(null) }
    val run: (suspend () -> String) -> Unit = { block ->
        scope.launch { message = "…"; message = runCatching { block() }.getOrElse { "Ошибка: ${it.message}" } }
    }
    return message to run
}

@Composable
internal fun Step(n: Int, text: String) {
    Text("$n. $text", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
}

@Composable
private fun Status(message: String?) = app.yearbook.ui.StatusMessage(message)

@Composable
internal fun LinkButton(vm: AppViewModel, text: String, url: String) {
    OutlinedButton(onClick = { vm.platform.openUrl(url) }) { Text("$text ↗") }
}

@Composable
private fun CopyLine(vm: AppViewModel, value: String) {
    var copied by remember(value) { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onClick = { vm.platform.copyToClipboard(value); copied = true }) { Text(if (copied) "Скопировано" else "Копировать") }
    }
}

/** Отключение в два нажатия: оно действует на все устройства аккаунта. */
@Composable
private fun DisconnectButton(vm: AppViewModel, service: String, run: (suspend () -> String) -> Unit, onDone: () -> Unit = {}) {
    var confirm by remember { mutableStateOf(false) }
    TextButton(onClick = {
        if (!confirm) confirm = true
        else { confirm = false; run { vm.disconnect(service).also { onDone() } } }
    }) { Text(if (!confirm) "Отключить" else if (vm.graph.connections.active) "Точно отключить на всех устройствах?" else "Точно отключить?") }
}

@Composable
fun SteamCard(vm: AppViewModel) {
    val (message, run) = rememberRunner()
    var current by remember { mutableStateOf(vm.setting(Settings.STEAM_ID)) }
    var hasKey by remember { mutableStateOf(vm.hasSecret(Settings.SECRET_STEAM_KEY)) }
    var profile by remember { mutableStateOf("") }
    var key by remember { mutableStateOf("") }

    SectionCard("Steam") {
        Text(
            when {
                current != null && hasKey -> "✓ Подключён: профиль $current"
                else -> "Нужны две вещи: ваш профиль и личный ключ Web API (бесплатно, 1 минута)."
            },
            style = MaterialTheme.typography.bodyMedium,
        )

        Step(1, "Профиль" + (current?.let { " — $it" } ?: ""))
        if (vm.platform.isDesktop) {
            Button(onClick = { run { vm.detectSteamProfile().also { current = it }.let { "Найден профиль $it" } } }) {
                Text("Найти в установленном Steam")
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                profile, { profile = it }, singleLine = true, modifier = Modifier.weight(1f),
                label = { Text("…или ссылка на профиль Steam") },
                placeholder = { Text("https://steamcommunity.com/profiles/7656…") },
            )
            TextButton(enabled = profile.isNotBlank(), onClick = {
                run { vm.applySteamProfile(profile).also { current = it; profile = "" }.let { "Профиль сохранён: $it" } }
            }) { Text("Сохранить") }
        }

        Step(2, "Ключ Web API" + if (hasKey) " — сохранён" else "")
        EmptyHint("На странице ключа в поле «Domain» впишите что угодно, например localhost, и скопируйте ключ сюда.")
        LinkButton(vm, "Получить ключ", "https://steamcommunity.com/dev/apikey")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                key, { key = it }, singleLine = true, modifier = Modifier.weight(1f),
                label = { Text(if (hasKey) "Заменить ключ" else "Ключ Web API") },
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            )
            TextButton(enabled = key.isNotBlank(), onClick = {
                vm.saveSecret(Settings.SECRET_STEAM_KEY, key); key = ""; hasKey = true
                run { vm.platform.reloadCollectors(); vm.refreshConnections(); "Ключ сохранён. Библиотека Steam подтянется в течение пары минут." }
            }) { Text("Сохранить") }
        }

        Step(3, "Чтобы видеть текущую игру, откройте «Игровую информацию»")
        LinkButton(vm, "Настройки приватности Steam", "https://steamcommunity.com/my/edit/settings")
        if (current != null || hasKey) DisconnectButton(vm, ConnectionSync.STEAM, run) { current = null; hasKey = false }
        Status(message)
    }
}

/**
 * Spotify и MyAnimeList: вход через браузер (OAuth PKCE). Нужен Client ID приложения, зарегистрированного
 * у сервиса. Если он вшит в сборку ([BuiltInKeys]), пользователю остаётся одна кнопка «Войти».
 */
@Composable
fun OAuthCard(
    vm: AppViewModel,
    title: String,
    provider: String,
    clientIdKey: String,
    builtIn: String?,
    registerUrl: String,
    registerSteps: List<String>,
    hint: String? = null,
) {
    val (message, run) = rememberRunner()
    var ownId by remember { mutableStateOf(vm.setting(clientIdKey).orEmpty()) }
    var showOwn by remember { mutableStateOf(false) }
    val ready = ownId.isNotBlank() || builtIn != null
    val connections by vm.connections.collectAsState()
    val info = connections.firstOrNull { it.name == title }

    SectionCard(title) {
        if (info?.ok == true) {
            Text("✓ ${info.text.replaceFirstChar { it.uppercase() }}", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyLarge)
        }
        if (ready) {
            val connected = info?.ok == true
            val onClick = {
                run {
                    vm.platform.login(provider).getOrThrow(); vm.platform.reloadCollectors(); vm.refreshConnections()
                    "$title подключён. Данные подтянутся в течение пары минут."
                }
            }
            if (connected) Row {
                OutlinedButton(onClick = onClick) { Text("Войти заново") }
                DisconnectButton(vm, title, run)
            } else Button(onClick = onClick) { Text("Войти в $title") }
            if (!connected && hint != null) EmptyHint(hint)
            if (!connected) EmptyHint("Откроется браузер: войдите и разрешите доступ — окно можно будет закрыть.")
        } else {
            EmptyHint("Один раз зарегистрируйте своё приложение у $title — это бесплатно. Потом здесь останется только кнопка «Войти».")
        }

        if (!ready || showOwn) {
            Step(1, "Создайте приложение")
            LinkButton(vm, "Открыть $title для разработчиков", registerUrl)
            registerSteps.forEach { EmptyHint("• $it") }
            Step(2, "Добавьте оба адреса перенаправления (Redirect URI)")
            redirects(provider).forEach { CopyLine(vm, it) }
            Step(3, "Скопируйте Client ID сюда")
            Row(verticalAlignment = Alignment.CenterVertically) {
                var draft by remember { mutableStateOf(ownId) }
                OutlinedTextField(draft, { draft = it }, label = { Text("Client ID") }, singleLine = true, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    vm.saveSetting(clientIdKey, draft); ownId = draft.trim(); vm.platform.reloadCollectors()
                }) { Text("Сохранить") }
            }
        } else if (builtIn != null || ownId.isNotBlank()) {
            TextButton(onClick = { showOwn = true }) { Text("Использовать свой Client ID") }
        }
        Status(message)
    }
}

@Composable
fun SpotifyCard(vm: AppViewModel) = OAuthCard(
    vm, "Spotify", "spotify", Settings.SPOTIFY_CLIENT_ID, BuiltInKeys.spotifyClientId,
    "https://developer.spotify.com/dashboard",
    listOf(
        "Create app → любое имя и описание",
        "В «Which API/SDKs» отметьте Web API",
        "Spotify разрешает API только аккаунтам с Premium",
    ),
)

/** История за прошлое: API Spotify отдаёт только последние 50 треков, остальное — из выгрузки данных. */
@Composable
fun SpotifyExportCard(vm: AppViewModel) {
    val (message, run) = rememberRunner()
    var help by remember { mutableStateOf(false) }
    SectionCard("История Spotify за прошлое") {
        EmptyHint("Yearbook видит музыку только с момента подключения. Всё, что было раньше, есть в выгрузке данных Spotify.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = {
                run {
                    val texts = vm.platform.pickExport("Выгрузка Spotify: архив или StreamingHistory_music_*.json")
                    if (texts.isEmpty()) "Файл не выбран" else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { vm.importSpotify(texts) }
                }
            }) { Text("Импорт выгрузки") }
            TextButton(onClick = { help = !help }) { Text(if (help) "Скрыть" else "Как получить") }
        }
        if (help) {
            Step(1, "Откройте страницу конфиденциальности Spotify и войдите")
            LinkButton(vm, "Открыть страницу", "https://www.spotify.com/account/privacy/")
            Step(2, "В разделе «Скачать данные» отметьте данные аккаунта (последний год) или расширенную историю (за всё время) и подтвердите запрос в письме")
            Step(3, "Когда придёт ссылка, скачайте архив и выберите его здесь; распаковывать не нужно")
            EmptyHint("Данные аккаунта обычно готовы за несколько дней, расширенная история — дольше.")
            EmptyHint("Из архива читается только история прослушиваний. Повторный импорт не создаёт дублей. Обложки и жанры подтянутся постепенно.")
        }
        Status(message)
    }
}

@Composable
fun MalCard(vm: AppViewModel) = OAuthCard(
    vm, "MyAnimeList", "mal", Settings.MAL_CLIENT_ID, BuiltInKeys.malClientId,
    "https://myanimelist.net/apiconfig/create",
    listOf(
        "App Type — other",
        "Homepage URL — любой, например https://localhost",
        "Остальные поля — произвольно",
    ),
    hint = "Вход не обязателен: аниме и мангу можно вести прямо здесь. После входа списки объединятся, а о расхождениях приложение спросит.",
)

/** Жанры и обложки игр вне Steam. Необязательно, поэтому свёрнуто. */
@Composable
fun MetadataCard(vm: AppViewModel, secretField: @Composable (key: String, label: String) -> Unit, settingField: @Composable (key: String, label: String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    SectionCard("Обложки и жанры игр (необязательно)") {
        EmptyHint("Для игр вне Steam: HoYoverse, эмуляторы, standalone. Без ключей всё работает, просто без обложек.")
        if (!open) {
            TextButton(onClick = { open = true }) { Text("Настроить") }
            return@SectionCard
        }
        Step(1, "RAWG — проще всего: один ключ")
        LinkButton(vm, "Получить ключ RAWG", "https://rawg.io/apidocs")
        secretField(Settings.SECRET_RAWG, "RAWG API key")
        Step(2, "или IGDB — через приложение Twitch")
        LinkButton(vm, "Консоль Twitch", "https://dev.twitch.tv/console/apps")
        EmptyHint("• Register Your Application → OAuth Redirect URL: http://localhost, Category: Application Integration")
        EmptyHint("• Client Type: Confidential → New Secret")
        if (BuiltInKeys.igdbClientId == null) settingField(Settings.IGDB_CLIENT_ID, "IGDB Client ID")
        secretField(Settings.SECRET_IGDB, "IGDB Client Secret")
    }
}

