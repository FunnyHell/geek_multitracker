package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.yearbook.analytics.Ranked
import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory
import app.yearbook.social.CommonItem
import app.yearbook.social.Friend
import app.yearbook.social.FriendStatus
import app.yearbook.social.ProfileItem
import app.yearbook.social.ProfilePeriod
import app.yearbook.social.SharedProfile
import app.yearbook.social.commonItems
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.SectionCard
import app.yearbook.ui.StatusMessage
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.theme.CategoryColors
import app.yearbook.ui.theme.NumberStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun ago(vm: AppViewModel, ms: Long): String {
    val min = (vm.graph.clock.nowMs() - ms) / 60_000
    return when {
        min < 1 -> "только что"
        min < 60 -> "$min мин назад"
        min < 24 * 60 -> "${min / 60} ч назад"
        else -> Fmt.date(Calendar.localDate(ms, vm.graph.clock.utcOffsetMinutes(ms)))
    }
}

/** Первая буква ника в кружке — аватар без загрузки картинок. */
@Composable
private fun Initial(nick: String, size: Int = 36) {
    val hue = (nick.lowercase().hashCode() and 0xffffff).let { Color(0xFF000000 or (it.toLong() and 0x7f7f7f) or 0x404040) }
    Box(Modifier.size(size.dp).clip(CircleShape).background(hue), contentAlignment = Alignment.Center) {
        Text(nick.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.Bold)
    }
}

/** Друзья: свой профиль, заявки, список. Всё — на своём сервере Yearbook. */
@Composable
fun FriendsScreen(vm: AppViewModel, width: WidthClass) {
    val social = vm.graph.social
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) }
    var friends by remember { mutableStateOf<List<Friend>?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun act(block: suspend () -> String?) {
        busy = true
        scope.launch {
            status = runCatching { withContext(Dispatchers.Default) { block() } }.getOrElse { "Ошибка: ${it.message}" }
            busy = false
            version++
        }
    }
    LaunchedEffect(version, social.available) {
        if (!social.available) return@LaunchedEffect
        runCatching { withContext(Dispatchers.Default) { social.friends() } }.onSuccess { friends = it }.onFailure { status = "Ошибка: ${it.message}" }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!social.available) {
            SectionCard("Друзья") {
                EmptyHint("Друзья живут на вашем сервере Yearbook. Войдите в аккаунт: Настройки → «Аккаунт и синхронизация».")
            }
            return@Column
        }
        SectionCard("Мой профиль для друзей") {
            var share by remember { mutableStateOf(vm.shareWithFriends) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Делиться статистикой с друзьями", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Итоги текущего года и месяца: часы по разделам, топы игр, артистов, аниме, манги и фильмов. " +
                            "Без истории по дням и времени. Видят только подтверждённые друзья.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(share, enabled = !busy, onCheckedChange = { on -> share = on; act { vm.setSharing(on) } })
            }
            if (share) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    vm.profilePublishedAt?.let { "Обновлён ${ago(vm, it)} · обновляется сам раз в полчаса" } ?: "Ещё не опубликован",
                    Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(enabled = !busy, onClick = { act { vm.publishProfile() } }) { Text("Обновить сейчас") }
            }
        }
        SectionCard("Добавить друга") {
            var nick by remember { mutableStateOf("") }
            fun send() {
                val n = nick.trim().ifEmpty { return }
                act {
                    when (social.add(n)) {
                        FriendStatus.FRIEND -> "Теперь вы друзья с $n"
                        else -> "Заявка отправлена: $n увидит её у себя в «Друзьях»"
                    }.also { nick = "" }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    nick, { nick = it }, singleLine = true, modifier = Modifier.weight(1f), placeholder = { Text("Ник на сервере") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }),
                )
                Button(enabled = !busy && nick.isNotBlank(), onClick = { send() }) { Text("Отправить заявку") }
            }
            EmptyHint("Ваш ник — ${vm.graph.account.nick}. Друг тоже должен быть на этом сервере.")
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        StatusMessage(status)
        val list = friends ?: return@Column
        val incoming = list.filter { it.status == FriendStatus.INCOMING }
        val mine = list.filter { it.status == FriendStatus.FRIEND }
        val outgoing = list.filter { it.status == FriendStatus.OUTGOING }
        if (incoming.isNotEmpty()) SectionCard("Заявки в друзья · ${incoming.size}") {
            incoming.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Initial(f.nick)
                    Text(f.nick, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Button(enabled = !busy, onClick = { act { social.accept(f.nick); "Теперь вы друзья с ${f.nick}" } }) { Text("Принять") }
                    TextButton(enabled = !busy, onClick = { act { social.remove(f.nick); "Заявка отклонена" } }) { Text("Отклонить") }
                }
            }
        }
        SectionCard(if (mine.isEmpty()) "Друзья" else "Друзья · ${mine.size}") {
            if (mine.isEmpty()) EmptyHint("Пока никого. Отправьте заявку по нику — когда друг её примет, здесь появится сравнение статистики.")
            mine.forEach { f -> FriendRow(vm, f, busy) { act { social.remove(f.nick); "${f.nick} удалён из друзей" } } }
        }
        if (outgoing.isNotEmpty()) SectionCard("Ждут ответа") {
            outgoing.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Initial(f.nick, 30)
                    Text(f.nick, Modifier.weight(1f))
                    Text("с ${ago(vm, f.since)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(enabled = !busy, onClick = { act { social.remove(f.nick); "Заявка отозвана" } }) { Text("Отозвать") }
                }
            }
        }
        TextButton(onClick = { version++ }) { Text("Обновить список") }
    }
}

@Composable
private fun FriendRow(vm: AppViewModel, f: Friend, busy: Boolean, onRemove: () -> Unit) {
    var confirm by remember(f.nick) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.nav.open(Entity.Friend(f.nick)) }.padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Initial(f.nick)
        Column(Modifier.weight(1f)) {
            Text(f.nick, style = MaterialTheme.typography.titleSmall)
            Text(
                f.profileUpdatedAt?.let { "статистика от ${ago(vm, it)}" } ?: "не делится статистикой",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (confirm) {
            TextButton(enabled = !busy, onClick = { confirm = false; onRemove() }) { Text("Да, удалить", color = MaterialTheme.colorScheme.error) }
            TextButton(onClick = { confirm = false }) { Text("Нет") }
        } else {
            TextButton(onClick = { confirm = true }) { Text("Удалить") }
            Text("Сравнить →", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

// ---------------------------------------------------------------- Сравнение с другом

/** Сравнение с другом: итоги, разделы, общее и его топы. */
@Composable
fun FriendPage(vm: AppViewModel, nick: String, width: WidthClass) {
    var theirs by remember(nick) { mutableStateOf<SharedProfile?>(null) }
    var mine by remember { mutableStateOf<SharedProfile?>(null) }
    var error by remember(nick) { mutableStateOf<String?>(null) }
    var key by rememberSaveable { mutableStateOf(SharedProfile.YEAR) }
    LaunchedEffect(nick) {
        runCatching { withContext(Dispatchers.Default) { vm.graph.social.profile(nick) } }.onSuccess { theirs = it }.onFailure { error = it.message }
        mine = runCatching { vm.myProfile() }.getOrNull()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Initial(nick, 52)
            Column(Modifier.weight(1f)) {
                Text(nick, style = MaterialTheme.typography.headlineSmall)
                theirs?.let { Text("статистика от ${ago(vm, it.updatedAt)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        }
        val t = theirs
        if (t == null) {
            if (error != null) EmptyHint(if ("опубликован" in error!!) "$nick пока не делится статистикой." else "Ошибка: $error")
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(SharedProfile.YEAR to "Год", SharedProfile.MONTH to "Месяц").forEach { (k, label) ->
                FilterChip(k == key, { key = k }, label = { Text(t.periods[k]?.label ?: label) })
            }
        }
        val tp = t.periods[key]
        val mp = mine?.periods?.get(key)
        if (tp == null) { EmptyHint("За этот период данных нет."); return@Column }
        val wide = width != WidthClass.COMPACT
        Totals(nick, mp, tp)
        Categories(nick, mp, tp)
        val common = listOfNotNull(
            Triple("Игры", ActivityCategory.GAMES, commonItems(mp?.games.orEmpty(), tp.games)),
            Triple("Артисты", ActivityCategory.MUSIC, commonItems(mp?.artists.orEmpty(), tp.artists)),
            Triple("Аниме", ActivityCategory.ANIME, commonItems(mp?.anime.orEmpty(), tp.anime)),
            Triple("Манга", ActivityCategory.MANGA, commonItems(mp?.manga.orEmpty(), tp.manga)),
            Triple("Фильмы и сериалы", ActivityCategory.MOVIES, commonItems(mp?.watched.orEmpty(), tp.watched)),
        ).filter { it.third.isNotEmpty() }
        SectionCard("Общее") {
            if (common.isEmpty()) EmptyHint(if (mp == null) "Считаем вашу статистику…" else "Пересечений в топах за этот период нет.")
            common.forEach { (title, cat, items) -> CommonBlock(title, CategoryColors.of(cat), nick, items) }
        }
        val tops = listOf(
            Triple("Игры", ActivityCategory.GAMES, tp.games), Triple("Артисты", ActivityCategory.MUSIC, tp.artists),
            Triple("Аниме", ActivityCategory.ANIME, tp.anime), Triple("Манга", ActivityCategory.MANGA, tp.manga),
            Triple("Фильмы и сериалы", ActivityCategory.MOVIES, tp.watched),
        ).filter { it.third.isNotEmpty() }
        tops.chunked(if (wide) 2 else 1).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (title, cat, items) ->
                    SectionCard("$title · $nick", Modifier.weight(1f)) { RankList(items.take(10).ranked(), CategoryColors.of(cat)) }
                }
                if (row.size == 1 && wide) Box(Modifier.weight(1f))
            }
        }
        if (key == SharedProfile.YEAR && t.allTimeGames.isNotEmpty()) SectionCard("Игры $nick за всё время") {
            RankList(t.allTimeGames.take(10).ranked(), CategoryColors.of(ActivityCategory.GAMES))
        }
    }
}

private fun List<ProfileItem>.ranked() = map { Ranked(it.name, it.name, it.image, it.ms, it.count) }

@Composable
private fun Totals(nick: String, mine: ProfilePeriod?, theirs: ProfilePeriod) {
    SectionCard("Всего за ${theirs.label.lowercase()}") {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            listOf("Вы" to mine, nick to theirs).forEach { (who, p) ->
                Column(Modifier.weight(1f)) {
                    Text(p?.let { Fmt.hours(it.totalMs) } ?: "…", style = NumberStyle)
                    Text(who, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    p?.let {
                        Text(
                            "${Fmt.plural(it.activeDays.toLong(), "активный день", "активных дня", "активных дней")} · " +
                                "${Fmt.plural(it.plays.toLong(), "трек", "трека", "треков")} · ${it.animeEpisodes} сер.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** Разделы парами полос: верхняя — вы, нижняя — друг; длина — от максимума по обоим. */
@Composable
private fun Categories(nick: String, mine: ProfilePeriod?, theirs: ProfilePeriod) {
    val cats = (theirs.byCategory.keys + mine?.byCategory?.keys.orEmpty()).distinct()
        .sortedByDescending { (theirs.byCategory[it] ?: 0) + (mine?.byCategory?.get(it) ?: 0) }
    if (cats.isEmpty()) return
    val max = cats.maxOf { maxOf(theirs.byCategory[it] ?: 0, mine?.byCategory?.get(it) ?: 0) }.coerceAtLeast(1)
    val track = MaterialTheme.colorScheme.surfaceContainerHigh
    SectionCard("По разделам") {
        cats.forEach { c ->
            val color = CategoryColors.of(c)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(Fmt.category(c), style = MaterialTheme.typography.labelLarge)
                listOf("Вы" to (mine?.byCategory?.get(c) ?: 0L), nick to (theirs.byCategory[c] ?: 0L)).forEachIndexed { i, (who, ms) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(who, Modifier.width(90.dp), style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.weight(1f).height(10.dp).background(track, RoundedCornerShape(5.dp))) {
                            Box(
                                Modifier.fillMaxWidth((ms.toFloat() / max).coerceIn(0f, 1f)).height(10.dp)
                                    .background(if (i == 0) color else color.copy(alpha = 0.5f), RoundedCornerShape(5.dp)),
                            )
                        }
                        Text(Fmt.hours(ms), Modifier.width(80.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
                    }
                }
            }
        }
    }
}

@Composable
private fun CommonBlock(title: String, color: Color, nick: String, items: List<CommonItem>) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    items.take(8).forEach { c ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Text(c.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("вы ${Fmt.hours(c.mineMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$nick ${Fmt.hours(c.theirsMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}
