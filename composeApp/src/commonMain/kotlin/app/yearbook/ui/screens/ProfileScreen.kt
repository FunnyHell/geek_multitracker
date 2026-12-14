package app.yearbook.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Avatar
import app.yearbook.ui.Destination
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.SectionCard
import app.yearbook.ui.TopActions

/**
 * Профиль: вход и регистрация, ник, синхронизация, устройства. На телефоне отсюда же открываются все разделы —
 * в нижнюю панель помещаются не все.
 */
@Composable
fun ProfileScreen(vm: AppViewModel, compact: Boolean, onOpen: (Destination) -> Unit) {
    val nick by vm.nick.collectAsState()
    val sections by vm.sections.collectAsState()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // На телефоне кнопки — отдельной строкой: рядом с ником и пояснением им тесно.
        if (compact) Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onOpen(Destination.OVERVIEW) }) { Icon(AppIcons.Back, "Назад") }
            Spacer(Modifier.weight(1f))
            TopActions(showProfile = false)
            IconButton(onClick = { onOpen(Destination.SETTINGS) }) { Icon(AppIcons.Settings, "Настройки") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Avatar(nick, 52)
            Column(Modifier.weight(1f)) {
                Text(nick ?: "Вы не вошли", style = MaterialTheme.typography.headlineSmall, maxLines = 1)
                Text(
                    if (nick == null) "Всё работает и без входа. Аккаунт нужен для синхронизации и друзей."
                    else vm.lastSyncAgo()?.let { "Синхронизация — $it" } ?: "Ещё не синхронизировано",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (!compact) TopActions(showProfile = false)
        }
        if (compact) SectionCard("Все разделы") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (sections.filter { it.visible }.map { it.value } + Destination.SETTINGS).forEach { d ->
                    AssistChip(onClick = { onOpen(d) }, label = { Text(d.title) }, leadingIcon = { Icon(d.icon, null, Modifier.size(18.dp)) })
                }
            }
            EmptyHint("Что показывать внизу экрана, выбирается в настройках → «Разделы».")
        }
        AccountCard(vm)
    }
}
