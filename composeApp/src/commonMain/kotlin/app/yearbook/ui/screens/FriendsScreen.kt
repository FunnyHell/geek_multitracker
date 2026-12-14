package app.yearbook.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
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
import app.yearbook.social.NowState
import app.yearbook.social.ProfilePeriod
import app.yearbook.social.SharedProfile
import app.yearbook.social.commonItems
import app.yearbook.social.duels
import app.yearbook.social.peakHour
import app.yearbook.social.suggestions
import app.yearbook.social.tasteMatch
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
    val now = rememberFriendsNow(vm)
    LaunchedEffect(version, social.available) {
        if (!social.available) return@LaunchedEffect
        runCatching { withContext(Dispatchers.Default) { social.friends() } }.onSuccess { friends = it }.onFailure { status = "Ошибка: ${it.message}" }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!social.available) {
            SectionCard("Друзья") {
                EmptyHint("Друзья живут на вашем сервере Yearbook. Войдите в аккаунт или зарегистрируйтесь в профиле — он внизу слева, на телефоне — кружок вверху справа.")
            }
            return@Column
        }
        SectionCard("Мой профиль для друзей") {
            var share by remember { mutableStateOf(vm.shareWithFriends) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Делиться статистикой с друзьями", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Итоги текущего года и месяца: часы по разделам, топы и жанры игр, артистов, аниме, манги и фильмов, " +
                            "время по часам суток и дням недели, итоги по месяцам. Без дат и истории сессий. Видят только подтверждённые друзья.",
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
            NowSwitches(vm)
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
                    app.yearbook.ui.Avatar(f.nick)
                    Text(f.nick, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    Button(enabled = !busy, onClick = { act { social.accept(f.nick); "Теперь вы друзья с ${f.nick}" } }) { Text("Принять") }
                    TextButton(enabled = !busy, onClick = { act { social.remove(f.nick); "Заявка отклонена" } }) { Text("Отклонить") }
                }
            }
        }
        SectionCard(if (mine.isEmpty()) "Друзья" else "Друзья · ${mine.size}") {
            if (mine.count { it.profileUpdatedAt != null } >= 2) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Сравнить всех сразу: рейтинг, лидеры, совместимость и общее", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = { vm.nav.open(Entity.Compare()) }) { Text("Сравнить компанию") }
                }
            }
            if (mine.isEmpty()) EmptyHint("Пока никого. Отправьте заявку по нику — когда друг её примет, здесь появится сравнение статистики.")
            mine.forEach { f -> FriendRow(vm, f, now.of(f.nick), busy) { act { social.remove(f.nick); "${f.nick} удалён из друзей" } } }
        }
        if (outgoing.isNotEmpty()) SectionCard("Ждут ответа") {
            outgoing.forEach { f ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    app.yearbook.ui.Avatar(f.nick, 30)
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
private fun FriendRow(vm: AppViewModel, f: Friend, now: NowState?, busy: Boolean, onRemove: () -> Unit) {
    var confirm by remember(f.nick) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { vm.nav.open(Entity.Friend(f.nick)) }.padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        app.yearbook.ui.Avatar(f.nick)
        Column(Modifier.weight(1f)) {
            Text(f.nick, style = MaterialTheme.typography.titleSmall)
            if (now != null) NowLines(now) else Text(
                f.profileUpdatedAt?.let { "статистика: ${ago(vm, it)}" } ?: "не делится статистикой",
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

/** Сравнение с другом: итоги, разделы, общее и топы друга. */
@Composable
fun FriendPage(vm: AppViewModel, nick: String, width: WidthClass) {
    var theirs by remember(nick) { mutableStateOf<SharedProfile?>(null) }
    var mine by remember { mutableStateOf<SharedProfile?>(null) }
    var error by remember(nick) { mutableStateOf<String?>(null) }
    var key by rememberSaveable { mutableStateOf(SharedProfile.YEAR) }
    val now = rememberFriendsNow(vm)
    LaunchedEffect(nick) {
        runCatching { withContext(Dispatchers.Default) { vm.graph.social.profile(nick) } }.onSuccess { theirs = it }.onFailure { error = it.message }
        mine = runCatching { vm.myProfile() }.getOrNull()
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            app.yearbook.ui.Avatar(nick, 52)
            Column(Modifier.weight(1f)) {
                Text(nick, style = MaterialTheme.typography.headlineSmall)
                theirs?.let { Text("статистика: ${ago(vm, it.updatedAt)}", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                now.of(nick)?.let { NowLines(it, onOpen = { i -> vm.openShared(i.name, i.ref) }) }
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
        if (mp != null) {
            if (wide) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Match(nick, mp, tp, Modifier.weight(1f))
                Duels(nick, mp, tp, Modifier.weight(1f))
            } else { Match(nick, mp, tp); Duels(nick, mp, tp) }
        }
        Categories(nick, mp, tp)
        val common = listOfNotNull(
            Triple("Игры", ActivityCategory.GAMES, commonItems(mp?.games.orEmpty(), tp.games)),
            Triple("Жанры игр", ActivityCategory.GAMES, commonItems(mp?.gameGenres.orEmpty(), tp.gameGenres)),
            Triple("Артисты", ActivityCategory.MUSIC, commonItems(mp?.artists.orEmpty(), tp.artists)),
            Triple("Жанры музыки", ActivityCategory.MUSIC, commonItems(mp?.musicGenres.orEmpty(), tp.musicGenres)),
            Triple("Аниме", ActivityCategory.ANIME, commonItems(mp?.anime.orEmpty(), tp.anime)),
            Triple("Жанры аниме", ActivityCategory.ANIME, commonItems(mp?.animeGenres.orEmpty(), tp.animeGenres)),
            Triple("Манга", ActivityCategory.MANGA, commonItems(mp?.manga.orEmpty(), tp.manga)),
            Triple("Фильмы и сериалы", ActivityCategory.MOVIES, commonItems(mp?.watched.orEmpty(), tp.watched)),
        ).filter { it.third.isNotEmpty() }
        SectionCard("Общее") {
            if (common.isEmpty()) EmptyHint(if (mp == null) "Считаем вашу статистику…" else "Пересечений в топах за этот период нет.")
            common.forEach { (title, cat, items) ->
                val genre = when (cat) {
                    ActivityCategory.GAMES -> app.yearbook.domain.GenreDomain.GAME
                    ActivityCategory.MUSIC -> app.yearbook.domain.GenreDomain.MUSIC
                    else -> app.yearbook.domain.GenreDomain.ANIME
                }.takeIf { title.startsWith("Жанры") }
                CommonBlock(title, CategoryColors.of(cat), nick, items) { c -> if (genre != null) vm.nav.open(Entity.Genre(genre, c.name)) else vm.openShared(c.name, c.ref) }
            }
        }
        if (mp != null) Suggestions(nick, mp, tp, vm::openShared)
        if (tp.hours.any { it > 0 }) Rhythm(nick, mp, tp)
        if (key == SharedProfile.YEAR && tp.months.size > 1) Months(nick, mp, tp)
        val tops = listOf(
            Triple("Игры", ActivityCategory.GAMES, tp.games), Triple("Артисты", ActivityCategory.MUSIC, tp.artists),
            Triple("Аниме", ActivityCategory.ANIME, tp.anime), Triple("Манга", ActivityCategory.MANGA, tp.manga),
            Triple("Фильмы и сериалы", ActivityCategory.MOVIES, tp.watched),
        ).filter { it.third.isNotEmpty() }
        tops.chunked(if (wide) 2 else 1).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { (title, cat, items) ->
                    SectionCard("$title · $nick", Modifier.weight(1f)) {
                        val top = items.take(10)
                        RankList(top.ranked(), CategoryColors.of(cat), onOpen = { r -> top.getOrNull(r.id.toInt())?.let(vm::openShared) })
                    }
                }
                if (row.size == 1 && wide) Box(Modifier.weight(1f))
            }
        }
        if (key == SharedProfile.YEAR && t.allTimeGames.isNotEmpty()) SectionCard("Игры $nick за всё время") {
            val top = t.allTimeGames.take(10)
            RankList(top.ranked(), CategoryColors.of(ActivityCategory.GAMES), onOpen = { r -> top.getOrNull(r.id.toInt())?.let(vm::openShared) })
        }
    }
}

/** id строки — индекс в списке: по нему клик находит исходную позицию со ссылкой. */
private fun List<ProfileItem>.ranked() = mapIndexed { i, it -> Ranked(i.toString(), it.name, it.image, it.ms, it.count) }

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
private fun CommonBlock(title: String, color: Color, nick: String, items: List<CommonItem>, onOpen: ((CommonItem) -> Unit)?) {
    Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 4.dp))
    items.take(8).forEach { c ->
        Row(
            (if (onOpen != null) Modifier.clip(RoundedCornerShape(6.dp)).clickable { onOpen(c) } else Modifier).padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Text(c.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("вы ${Fmt.hours(c.mineMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("$nick ${Fmt.hours(c.theirsMs)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
        }
    }
}

// ---------------------------------------------------------------- Подробные сравнения

private val Me = Color(0xFF6C8EF5)
private val Them = Color(0xFFF59E5C)

@Composable
private fun Legend(nick: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        listOf("Вы" to Me, nick to Them).forEach { (who, c) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(10.dp).background(c, CircleShape))
                Text(who, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun percent(v: Double) = "${(v * 100).toInt()}%"

/** Совместимость вкусов: общая цифра и по разделам. */
@Composable
private fun Match(nick: String, mine: ProfilePeriod, theirs: ProfilePeriod, modifier: Modifier = Modifier) {
    val m = tasteMatch(mine, theirs)
    SectionCard("Совместимость вкусов", modifier) {
        val overall = m.overall
        if (overall == null) { EmptyHint("Пока не с чем сравнить: топы пустые у кого-то из вас."); return@SectionCard }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(percent(overall), style = NumberStyle, color = MaterialTheme.colorScheme.primary)
            Text(
                when {
                    overall >= 0.5 -> "почти одно и то же"
                    overall >= 0.25 -> "много общего"
                    overall >= 0.08 -> "есть пересечения"
                    else -> "очень разные вкусы"
                },
                Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val track = MaterialTheme.colorScheme.surfaceContainerHigh
        m.byTopic.sortedByDescending { it.second }.forEach { (topic, v) ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(topic, Modifier.width(130.dp), style = MaterialTheme.typography.bodySmall)
                Box(Modifier.weight(1f).height(8.dp).background(track, RoundedCornerShape(4.dp))) {
                    Box(Modifier.fillMaxWidth(v.toFloat().coerceIn(0.02f, 1f)).height(8.dp).background(MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp)))
                }
                Text(percent(v), Modifier.width(40.dp), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
            }
        }
        EmptyHint("Доля общего во времени: 100% — одинаковые топы в тех же пропорциях.")
    }
}

/** «Кто больше»: по каждой метрике лидер и во сколько раз. */
@Composable
private fun Duels(nick: String, mine: ProfilePeriod, theirs: ProfilePeriod, modifier: Modifier = Modifier) {
    val rows = duels(mine, theirs)
    val myWins = rows.count { it.mine > it.theirs }
    val theirWins = rows.count { it.theirs > it.mine }
    SectionCard("Кто больше · $myWins : $theirWins", modifier) {
        rows.forEach { d ->
            fun fmt(v: Long) = if (d.isTime) Fmt.hoursShort(v) else v.toString()
            val lead = when {
                d.mine == d.theirs -> "поровну"
                d.mine > 0 && d.theirs > 0 && maxOf(d.mine, d.theirs).toDouble() / minOf(d.mine, d.theirs) < 1.1 -> "≈ поровну"
                d.mine == 0L || d.theirs == 0L -> if (d.mine > d.theirs) "только вы" else "только $nick"
                else -> {
                    val r = maxOf(d.mine, d.theirs).toDouble() / minOf(d.mine, d.theirs)
                    val x = if (r >= 10) r.toInt().toString() else ((r * 10).toInt() / 10.0).toString().replace('.', ',')
                    "×$x"
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(d.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(
                    fmt(d.mine), Modifier.width(78.dp), textAlign = TextAlign.End, maxLines = 1,
                    fontWeight = if (d.mine > d.theirs) FontWeight.Bold else FontWeight.Normal,
                    color = if (d.mine > d.theirs) Me else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    fmt(d.theirs), Modifier.width(78.dp), textAlign = TextAlign.End, maxLines = 1,
                    fontWeight = if (d.theirs > d.mine) FontWeight.Bold else FontWeight.Normal,
                    color = if (d.theirs > d.mine) Them else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(lead, Modifier.width(80.dp), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
        Legend(nick)
    }
}

/** Топы друга, которых нет в ваших: что можно попробовать. */
@Composable
private fun Suggestions(nick: String, mine: ProfilePeriod, theirs: ProfilePeriod, onOpen: (ProfileItem) -> Unit) {
    val blocks = listOf(
        Triple("Игры", ActivityCategory.GAMES, suggestions(mine.games, theirs.games)),
        Triple("Артисты", ActivityCategory.MUSIC, suggestions(mine.artists, theirs.artists)),
        Triple("Аниме", ActivityCategory.ANIME, suggestions(mine.anime, theirs.anime)),
        Triple("Манга", ActivityCategory.MANGA, suggestions(mine.manga, theirs.manga)),
        Triple("Фильмы и сериалы", ActivityCategory.MOVIES, suggestions(mine.watched, theirs.watched)),
    ).filter { it.third.isNotEmpty() }
    if (blocks.isEmpty()) return
    SectionCard("Что посоветует $nick") {
        EmptyHint("Любимое у $nick, чего нет в ваших топах за этот период.")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            blocks.forEach { (title, cat, items) ->
                Column(Modifier.width(220.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, color = CategoryColors.of(cat))
                    items.forEach { i ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { onOpen(i) }.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(i.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(Fmt.hoursShort(i.ms), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Парные столбики: вы и друг в одних осях (каждый нормирован на свой максимум — важна форма, а не объём).
 * Наведение мышью или касание выделяет столбик и показывает значения обоих.
 */
@Composable
private fun PairedBars(
    labels: List<String>, mine: List<Long>?, theirs: List<Long>, nick: String,
    barHeight: Int = 90, normalizeEach: Boolean = true, title: (Int) -> String = { labels[it] },
) {
    var sel by remember(labels) { mutableStateOf<Int?>(null) }
    val mMax = (mine?.maxOrNull() ?: 0L).coerceAtLeast(1)
    val tMax = theirs.maxOrNull()?.coerceAtLeast(1) ?: 1
    val common = maxOf(mMax, tMax)
    val n = labels.size
    Text(
        sel?.let { i -> "${title(i)}: вы — ${Fmt.hours(mine?.getOrNull(i) ?: 0)}, $nick — ${Fmt.hours(theirs.getOrNull(i) ?: 0)}" }
            ?: "Наведите или коснитесь столбика, чтобы увидеть часы",
        style = MaterialTheme.typography.bodySmall,
        color = if (sel != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        Modifier.fillMaxWidth().height(barHeight.dp).pointerInput(n) {
            awaitPointerEventScope {
                while (true) {
                    val e = awaitPointerEvent()
                    val x = e.changes.firstOrNull()?.position?.x ?: continue
                    sel = if (e.type == PointerEventType.Exit) null else (x / size.width * n).toInt().coerceIn(0, n - 1)
                }
            }
        },
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom,
    ) {
        labels.indices.forEach { i ->
            val alpha = if (sel == null || sel == i) 1f else 0.35f
            Row(Modifier.weight(1f).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(1.dp), verticalAlignment = Alignment.Bottom) {
                val m = (mine?.getOrNull(i) ?: 0L).toFloat() / (if (normalizeEach) mMax else common)
                val t = (theirs.getOrNull(i) ?: 0L).toFloat() / (if (normalizeEach) tMax else common)
                Box(Modifier.weight(1f).fillMaxHeight(m.coerceIn(0.01f, 1f)).background(Me.copy(alpha = alpha), RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)))
                Box(Modifier.weight(1f).fillMaxHeight(t.coerceIn(0.01f, 1f)).background(Them.copy(alpha = alpha), RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)))
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        labels.forEach { Text(it, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

private fun chronotype(h: Int?) = when (h) {
    null -> "—"
    in 5..10 -> "жаворонок"
    in 11..17 -> "дневной"
    in 18..22 -> "вечерний"
    else -> "сова"
}

/** Ритм: часы суток и дни недели. */
@Composable
private fun Rhythm(nick: String, mine: ProfilePeriod?, theirs: ProfilePeriod) {
    SectionCard("Когда вы активны") {
        val mh = mine?.hours?.takeIf { it.size == 24 }
        val myPeak = mh?.let(::peakHour)
        val theirPeak = peakHour(theirs.hours)
        Text(
            "Пик у вас — ${myPeak?.let { "$it:00" } ?: "—"} (${chronotype(myPeak)}), у $nick — ${theirPeak?.let { "$it:00" } ?: "—"} (${chronotype(theirPeak)})" +
                (if (myPeak != null && theirPeak != null) {
                    val gap = minOf(kotlin.math.abs(myPeak - theirPeak), 24 - kotlin.math.abs(myPeak - theirPeak))
                    if (gap <= 1) ". Хорошее время для совместной игры!" else ". Разница ${Fmt.plural(gap.toLong(), "час", "часа", "часов")}."
                } else "."),
            style = MaterialTheme.typography.bodyMedium,
        )
        PairedBars((0 until 24).map { if (it % 3 == 0) "$it" else "" }, mh, theirs.hours, nick, title = { "$it:00–${it + 1}:00" })
        if (theirs.weekdays.size == 7) {
            Text("По дням недели", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
            val days = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")
            PairedBars(days.map { it.take(2) }, mine?.weekdays?.takeIf { it.size == 7 }, theirs.weekdays, nick, barHeight = 70, title = { days[it].replaceFirstChar { c -> c.uppercase() } })
        }
        Legend(nick)
        EmptyHint("Каждый столбик — доля от своего максимума: сравнивается распорядок, а не количество часов.")
    }
}

/** Год по месяцам — в общих часах. */
@Composable
private fun Months(nick: String, mine: ProfilePeriod?, theirs: ProfilePeriod) {
    val keys = (theirs.months.keys + mine?.months?.keys.orEmpty()).sorted()
    SectionCard("По месяцам") {
        PairedBars(
            keys.map { Fmt.monthKey(it).take(3).lowercase() },
            mine?.let { m -> keys.map { m.months[it] ?: 0 } }, keys.map { theirs.months[it] ?: 0 }, nick,
            barHeight = 120, normalizeEach = false, title = { Fmt.monthKey(keys[it]) },
        )
        Legend(nick)
        val best = keys.maxByOrNull { theirs.months[it] ?: 0 }
        best?.let { EmptyHint("Самый насыщенный месяц у $nick — ${Fmt.monthKey(it).lowercase()}: ${Fmt.hours(theirs.months[it] ?: 0)}.") }
    }
}
