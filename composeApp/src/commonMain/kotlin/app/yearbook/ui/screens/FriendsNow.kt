package app.yearbook.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.domain.ActivityCategory
import app.yearbook.social.FriendNow
import app.yearbook.social.NowItem
import app.yearbook.social.NowPublisher
import app.yearbook.social.NowState
import app.yearbook.ui.AppIcons
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.Avatar
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.theme.CategoryColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Чем заняты друзья. [friends] null — ещё не узнали; [error] — почему не узнали. */
internal class FriendsNow(val friends: List<FriendNow>?, val error: String? = null) {
    fun of(nick: String): NowState? = friends?.firstOrNull { it.nick.equals(nick, ignoreCase = true) }?.state
}

/** Пока экран открыт, спрашиваем сервер каждые полминуты. Сервер без «Сейчас» или обрыв связи экран не ломают. */
@Composable
internal fun rememberFriendsNow(vm: AppViewModel): FriendsNow {
    val state by produceState(FriendsNow(null), vm) {
        while (true) {
            if (vm.graph.social.available) value = try {
                FriendsNow(withContext(Dispatchers.Default) { vm.graph.social.friendsNow() })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FriendsNow(null, if ("404" in e.message.orEmpty()) "Сервер пока не умеет «Сейчас»: его нужно обновить." else "Сервер не отвечает.")
            }
            delay(30_000)
        }
    }
    return state
}

/** «Играет в Deadlock · 40 мин» и «Слушает трек — исполнитель»: значок различает их и без цвета. */
@Composable
internal fun NowLines(now: NowState, onOpen: ((NowItem) -> Unit)? = null) {
    @Composable
    fun line(icon: ImageVector, what: String, color: Color, text: String, item: NowItem) {
        Row(
            (if (onOpen != null) Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen(item) } else Modifier).padding(vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(icon, what, Modifier.size(16.dp), tint = color)
            Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    now.game?.let { line(AppIcons.Games, "Играет", CategoryColors.of(ActivityCategory.GAMES), it.name + if (it.elapsedMs >= 60_000) " · ${Fmt.hours(it.elapsedMs)}" else "", it) }
    now.music?.let { line(AppIcons.Music, "Слушает", CategoryColors.of(ActivityCategory.MUSIC), it.name + it.by?.let { a -> " — $a" }.orEmpty(), it) }
}

/** Плитка обзора «Друзья сейчас». */
@Composable
internal fun FriendsNowCard(vm: AppViewModel) {
    val now = rememberFriendsNow(vm)
    SectionCard("Друзья сейчас") {
        val list = now.friends
        when {
            now.error != null -> EmptyHint(now.error)
            list == null -> EmptyHint("Загружаем…")
            list.isEmpty() -> EmptyHint("Никто не играет и не слушает музыку — или не показывает этого.")
            else -> list.forEach { f ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.nav.open(Entity.Friend(f.nick)) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Avatar(f.nick)
                    Column(Modifier.weight(1f)) {
                        Text(f.nick, style = MaterialTheme.typography.titleSmall)
                        NowLines(f.state)
                    }
                }
            }
        }
    }
}

/** Что показывать друзьям прямо сейчас. Отправляет демон на ПК, поэтому на телефоне переключателей нет. */
@Composable
internal fun NowSwitches(vm: AppViewModel) {
    if (!vm.platform.isDesktop) {
        EmptyHint("«Сейчас» — во что вы играете и что слушаете — показывает компьютер; включается там же, в «Друзьях».")
        return
    }
    @Composable
    fun row(key: String, title: String, text: String) {
        var on by remember { mutableStateOf(vm.graph.settings.flag(key)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(on, onCheckedChange = { on = it; vm.graph.settings[key] = it.toString() })
        }
    }
    row(NowPublisher.GAMES, "Показывать, во что я играю", "Название игры и сколько она уже идёт.")
    row(
        NowPublisher.MUSIC, "Показывать, что я слушаю",
        "Трек и исполнитель из Spotify и YouTube Music на этом компьютере. Обычные видео YouTube не показываются. " +
            "Сервер помнит только последнее состояние, несколько минут и без истории; видят его подтверждённые друзья.",
    )
}
