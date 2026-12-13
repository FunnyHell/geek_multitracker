package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.yearbook.account.ServerDevice
import app.yearbook.core.Calendar
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Аккаунт на нашем сервере: вход по нику и паролю, привязка устройства (новое или вместо старого),
 * синхронизация. Заменяет сопряжение в локальной сети — его код остался, но из интерфейса убран.
 */
@Composable
fun AccountCard(vm: AppViewModel) {
    val account = vm.graph.account
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun act(block: suspend () -> String) {
        busy = true
        scope.launch {
            status = runCatching { withContext(Dispatchers.Default) { block() } }.getOrElse { "Ошибка: ${it.message}" }
            busy = false
            version++
            vm.refreshConnections()
        }
    }
    SectionCard("Аккаунт и синхронизация") {
        val v = version // перечитать состояние после действий
        if (!account.loggedIn) {
            LoginForm(vm, busy) { server, nick, password, create ->
                act {
                    if (create) account.register(server, nick, password) else account.login(server, nick, password)
                    vm.platform.reloadCollectors()
                    if (create) "Аккаунт создан" else "Вход выполнен"
                }
            }
        } else if (!account.deviceBound) {
            BindDevice(vm, busy, v) { replaces ->
                act {
                    account.bindDevice(vm.graph.deviceName, vm.graph.devicePlatform, replaces)
                    vm.platform.syncNow()
                }
            }
        } else {
            Text("${account.nick} · ${account.server?.substringAfter("://")}", style = MaterialTheme.typography.titleSmall)
            EmptyHint("Данные шифруются на устройстве ключом, который знает только ваш пароль: сервер хранит шифротекст.")
            AutoSyncHint(vm, v)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = { act { vm.platform.syncNow() } }) { Text("Синхронизировать") }
                OutlinedButton(onClick = { vm.nav.open(app.yearbook.ui.Entity.Friends) }) { Text("Друзья →") }
                TextButton(enabled = !busy, onClick = { act { account.logout(); vm.platform.reloadCollectors(); "Вы вышли из аккаунта" } }) { Text("Выйти") }
            }
            ShareConnections(vm, busy, ::act)
            DeviceList(vm, v)
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(status)
    }
}

/** Как часто идёт автосинхронизация и когда была последняя. */
@Composable
private fun AutoSyncHint(vm: AppViewModel, version: Int) {
    val data by vm.dataVersion.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }
    val last = remember(version, data, tick) { vm.lastSyncAgo() }
    EmptyHint(
        (if (vm.platform.isDesktop) "Синхронизация идёт сама каждые 5 минут." else
            "Синхронизация идёт сама: при открытии, каждые 5 минут на экране и раз в час в фоне. При энергосбережении — только при открытии.") +
            (last?.let { " Последняя — $it." } ?: ""),
    )
}

@Composable
private fun ShareConnections(vm: AppViewModel, busy: Boolean, act: (suspend () -> String) -> Unit) {
    var on by remember { mutableStateOf(vm.graph.connections.enabled) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Общие подключения", style = MaterialTheme.typography.bodyLarge)
            EmptyHint(
                "Входы и ключи Steam, Spotify, MyAnimeList, HoYoLab и каталогов — одни на всех ваших устройствах. " +
                    "Сервер видит только шифротекст, но пароль от Yearbook открывает и их: он должен быть надёжным.",
            )
        }
        Switch(on, { on = it; act { vm.setShareConnections(it) } }, enabled = !busy)
    }
}

@Composable
private fun LoginForm(vm: AppViewModel, busy: Boolean, submit: (server: String, nick: String, password: String, create: Boolean) -> Unit) {
    var server by remember { mutableStateOf(vm.graph.account.server ?: "") }
    var nick by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var create by remember { mutableStateOf(false) }
    val valid = server.isNotBlank() && nick.trim().length >= 2 && password.length >= (if (create) 8 else 1) && (!create || password == repeat)
    // Enter (и кнопка на клавиатуре телефона): в последнем поле — отправить, в остальных — перейти к следующему.
    val next = KeyboardOptions(imeAction = ImeAction.Next)
    val passwordNext = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Next)
    val passwordDone = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done)
    val onEnter = KeyboardActions(onDone = { if (valid && !busy) submit(server, nick, password, create) })
    EmptyHint("Один аккаунт — все ваши устройства. Сервер общий для друзей; адрес даст тот, кто его поднял (инструкция — docs/SERVER.md).")
    OutlinedTextField(server, { server = it }, label = { Text("Адрес сервера") }, placeholder = { Text("https://yearbook.example.com") }, singleLine = true, keyboardOptions = next, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(nick, { nick = it }, label = { Text("Ник") }, singleLine = true, keyboardOptions = next, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(password, { password = it }, label = { Text("Пароль") }, singleLine = true, keyboardOptions = if (create) passwordNext else passwordDone, keyboardActions = onEnter, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
    if (create) {
        OutlinedTextField(repeat, { repeat = it }, label = { Text("Пароль ещё раз") }, singleLine = true, isError = repeat.isNotEmpty() && repeat != password, keyboardOptions = passwordDone, keyboardActions = onEnter, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
        EmptyHint("Пароль не уходит на сервер и восстановить его нельзя: забудете — данные на сервере не расшифровать (на устройствах они останутся). Минимум 8 символов.")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(enabled = valid && !busy, onClick = { submit(server, nick, password, create) }) { Text(if (create) "Создать аккаунт" else "Войти") }
        TextButton(onClick = { create = !create }) { Text(if (create) "У меня есть аккаунт" else "Регистрация") }
    }
}

@Composable
private fun BindDevice(vm: AppViewModel, busy: Boolean, version: Int, bind: (replaces: String?) -> Unit) {
    var devices by remember { mutableStateOf<List<ServerDevice>?>(null) }
    LaunchedEffect(version) { devices = runCatching { vm.graph.account.devices() }.getOrDefault(emptyList()) }
    Text("Это устройство — «${vm.graph.deviceName}»", style = MaterialTheme.typography.titleSmall)
    EmptyHint("Если вы переустановили систему или сменили телефон, выберите старое устройство — оно будет помечено как заменённое.")
    Button(enabled = !busy, onClick = { bind(null) }) { Text("Новое устройство") }
    val old = devices.orEmpty().filter { it.replacedBy == null && it.deviceId != vm.graph.identity.deviceId }
    old.forEach { d ->
        OutlinedButton(enabled = !busy, onClick = { bind(d.deviceId) }, modifier = Modifier.fillMaxWidth()) {
            Text("Заменяет: ${d.name} · ${d.platform} · был ${day(vm, d.lastSeenAt)}")
        }
    }
}

@Composable
private fun DeviceList(vm: AppViewModel, version: Int) {
    var devices by remember { mutableStateOf<List<ServerDevice>?>(null) }
    LaunchedEffect(version) { devices = runCatching { vm.graph.account.devices() }.getOrNull() }
    val list = devices ?: return
    Text("Устройства", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    list.forEach { d ->
        Row(Modifier.fillMaxWidth()) {
            Column(Modifier.weight(1f)) {
                Text(d.name + if (d.deviceId == vm.graph.identity.deviceId) " (это)" else "")
                Text(
                    d.platform + (d.replacedBy?.let { r -> " · заменено на «${list.firstOrNull { it.deviceId == r }?.name ?: "другое"}»" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(day(vm, d.lastSeenAt), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun day(vm: AppViewModel, ms: Long) = Fmt.date(Calendar.localDate(ms, vm.graph.clock.utcOffsetMinutes(ms)))
