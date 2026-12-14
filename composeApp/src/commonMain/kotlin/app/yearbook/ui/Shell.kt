package app.yearbook.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Первая буква ника в кружке — аватар без загрузки картинок. Без входа — силуэт. */
@Composable
fun Avatar(nick: String?, size: Int = 36) {
    if (nick.isNullOrBlank()) {
        Box(Modifier.size(size.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
            Icon(AppIcons.Profile, null, Modifier.size((size * 0.62f).dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val hue = (nick.lowercase().hashCode() and 0xffffff).let { Color(0xFF000000 or (it.toLong() and 0x7f7f7f) or 0x404040) }
    Box(Modifier.size(size.dp).clip(CircleShape).background(hue), contentAlignment = Alignment.Center) {
        Text(nick.take(1).uppercase(), color = Color.White, style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (size * 0.45f).sp))
    }
}

/**
 * Боковое меню: разделы прокручиваются, «Настройки» и профиль закреплены внизу.
 * [wide] — постоянное меню с подписями сбоку (широкое окно), иначе узкая рейка.
 */
@Composable
fun SideMenu(wide: Boolean, items: List<Destination>, current: Destination, nick: String?, syncedAgo: String?, onOpen: (Destination) -> Unit) {
    if (wide) PermanentDrawerSheet(Modifier.width(240.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp).padding(top = 12.dp)) {
            items.forEach { d -> DrawerRow(d, d == current) { onOpen(d) } }
        }
        Column(Modifier.padding(12.dp)) {
            DrawerRow(Destination.SETTINGS, current == Destination.SETTINGS) { onOpen(Destination.SETTINGS) }
            NavigationDrawerItem(
                selected = current == Destination.PROFILE,
                onClick = { onOpen(Destination.PROFILE) },
                icon = { Avatar(nick, 32) },
                label = {
                    Column {
                        Text(nick ?: "Войти", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (nick == null) "Синхронизация и друзья" else syncedAgo?.let { "Синхр. $it" } ?: "Профиль",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            )
        }
    } else NavigationRail {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) { items.forEach { d -> RailItem(d, d == current) { onOpen(d) } } }
        Spacer(Modifier.height(4.dp))
        RailItem(Destination.SETTINGS, current == Destination.SETTINGS) { onOpen(Destination.SETTINGS) }
        NavigationRailItem(
            selected = current == Destination.PROFILE,
            onClick = { onOpen(Destination.PROFILE) },
            icon = { Avatar(nick, 28) },
            label = { Text(nick ?: "Войти", maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp)) },
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun DrawerRow(d: Destination, selected: Boolean, onClick: () -> Unit) = NavigationDrawerItem(
    selected = selected, onClick = onClick, icon = { Icon(d.icon, null) }, label = { Text(d.title, maxLines = 1, softWrap = false) },
)

@Composable
private fun RailItem(d: Destination, selected: Boolean, onClick: () -> Unit) = NavigationRailItem(
    selected = selected, onClick = onClick, icon = { Icon(d.icon, d.title) }, label = { Text(d.title, maxLines = 1, softWrap = false) },
)
