package app.yearbook.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yearbook.analytics.Ranked
import app.yearbook.analytics.StoryCard
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Entity
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.DonutChart
import app.yearbook.ui.charts.Slice
import app.yearbook.ui.charts.WeekHourHeatmap
import app.yearbook.ui.theme.CategoryColors
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private const val AUTO_ADVANCE_MS = 7_000

/** Что умеют карточки: открыть сущность из топа (клик по строке не листает историю). */
private class StoryActions(val openRanked: (StoryCard.Domain, Ranked) -> Unit, val openGenre: (StoryCard.Domain, String) -> Unit, val openShared: (String, String?) -> Unit, val replay: () -> Unit)

@Composable
fun WrappedScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val choice by vm.period.collectAsState()
    // Истории не меняются, пока их смотрят: иначе автообновление данных возвращало бы к первой карточке.
    val base = remember(dashboard?.choice) { dashboard?.cards.orEmpty() }
    // Истории про друзей — перед финальной карточкой; грузятся с сервера, поэтому появляются чуть позже.
    var friendCards by remember(choice) { mutableStateOf(emptyList<StoryCard>()) }
    LaunchedEffect(choice) { friendCards = runCatching { vm.friendStoryCards(choice) }.getOrDefault(emptyList()) }
    val cards = remember(base, friendCards) {
        if (friendCards.isEmpty()) base
        else base.filter { it !is StoryCard.Outro } + friendCards + base.filterIsInstance<StoryCard.Outro>()
    }
    var index by remember(base) { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    var progress by remember(index, cards) { mutableFloatStateOf(0f) }
    val focus = remember { FocusRequester() }
    val last = index >= cards.lastIndex

    LaunchedEffect(index, cards, paused, held) {
        if (cards.isEmpty() || paused || held || last) return@LaunchedEffect
        val step = 50L
        while (progress < 1f) { delay(step); progress += step.toFloat() / AUTO_ADVANCE_MS }
        if (index < cards.lastIndex) index++
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun go(delta: Int) { index = (index + delta).coerceIn(0, (cards.size - 1).coerceAtLeast(0)) }
    val actions = StoryActions(
        openRanked = { d, r ->
            paused = true
            when (d) {
                StoryCard.Domain.GAMES -> vm.nav.open(Entity.Game(r.id))
                StoryCard.Domain.ARTISTS -> vm.nav.open(Entity.Artist(r.id))
                StoryCard.Domain.TRACKS -> vm.nav.open(Entity.Track(r.id))
                StoryCard.Domain.ALBUMS -> vm.nav.open(Entity.Album(r.id))
                StoryCard.Domain.ANIME, StoryCard.Domain.MANGA -> vm.nav.open(Entity.MalMedia(r.id))
                else -> Unit
            }
        },
        openGenre = { d, name ->
            paused = true
            val domain = when (d) {
                StoryCard.Domain.GAMES -> app.yearbook.domain.GenreDomain.GAME
                StoryCard.Domain.ANIME -> app.yearbook.domain.GenreDomain.ANIME
                StoryCard.Domain.MANGA -> app.yearbook.domain.GenreDomain.MANGA
                else -> app.yearbook.domain.GenreDomain.MUSIC
            }
            vm.nav.open(Entity.Genre(domain, name))
        },
        openShared = { name, ref -> paused = true; vm.openShared(name, ref) },
        replay = { index = 0; paused = false },
    )

    Column(
        Modifier.fillMaxSize().padding(12.dp).focusRequester(focus).focusable().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (e.key) {
                Key.DirectionRight, Key.Spacebar -> { go(1); true }
                Key.DirectionLeft -> { go(-1); true }
                Key.P, Key.K -> { paused = !paused; true }
                Key.MoveHome -> { index = 0; true }
                else -> false
            }
        },
    ) {
        PeriodBar(vm)
        if (cards.isEmpty()) { EmptyHint("Недостаточно данных для итогов за этот период."); return@Column }
        // Сегменты прогресса как в «историях»; по сегменту можно перейти сразу.
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            cards.indices.forEach { i ->
                LinearProgressIndicator(
                    progress = { if (i < index) 1f else if (i == index) (if (last) 1f else progress.coerceIn(0f, 1f)) else 0f },
                    modifier = Modifier.weight(1f).height(10.dp).padding(vertical = 3.5.dp).clip(RoundedCornerShape(2.dp)).clickable { index = i },
                    drawStopIndicator = {},
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { go(-1) }, enabled = index > 0) { Text("‹ Назад") }
            TextButton(onClick = { paused = !paused }) { Text(if (paused || held) "▶ Дальше" else "❚❚ Пауза") }
            TextButton(onClick = { go(1) }, enabled = !last) { Text("Вперёд ›") }
            Spacer(Modifier.weight(1f))
            Text(
                "${index + 1} / ${cards.size}" + if (friendCards.isNotEmpty()) " · есть истории про друзей" else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val compact = width == WidthClass.COMPACT
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .pointerInput(cards) {
                    detectTapGestures(
                        onPress = { held = true; tryAwaitRelease(); held = false },
                        onTap = { o -> if (o.x < size.width / 3) go(-1) else go(1) },
                    )
                }
                .pointerInput(cards) {
                    // Свайп на телефоне и тачпаде.
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onDragEnd = { if (dx < -80) go(1) else if (dx > 80) go(-1) },
                    ) { _, d -> dx += d }
                }
                .pointerInput(cards) {
                    // Колесо мыши: одна карточка на «щелчок».
                    awaitPointerEventScope {
                        while (true) {
                            val e = awaitPointerEvent()
                            if (e.type != PointerEventType.Scroll) continue
                            val dy = e.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy > 0.5f) go(1) else if (dy < -0.5f) go(-1)
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (compact) {
                StoryPager(cards, index) { StoryFrame(it, Modifier.fillMaxSize(), actions, live = true) }
            } else {
                // Широкий экран: текущая карточка по центру, соседние — уменьшенные по бокам (по ним можно щёлкнуть).
                Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    cards.getOrNull(index - 1)?.let {
                        StoryFrame(it, Modifier.fillMaxHeight(0.72f).aspectRatio(9f / 16f).scale(0.9f).alpha(0.35f).clickable { go(-1) }, actions, live = false)
                    }
                    Spacer(Modifier.padding(8.dp))
                    StoryPager(cards, index) { StoryFrame(it, Modifier.fillMaxHeight().aspectRatio(9f / 16f).widthIn(max = 520.dp), actions, live = true) }
                    Spacer(Modifier.padding(8.dp))
                    cards.getOrNull(index + 1)?.let {
                        StoryFrame(it, Modifier.fillMaxHeight(0.72f).aspectRatio(9f / 16f).scale(0.9f).alpha(0.35f).clickable { go(1) }, actions, live = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryPager(cards: List<StoryCard>, index: Int, content: @Composable (StoryCard) -> Unit) {
    AnimatedContent(
        targetState = index,
        transitionSpec = {
            val dir = if (targetState > initialState) 1 else -1
            (slideInHorizontally(tween(380, easing = FastOutSlowInEasing)) { it * dir / 3 } + fadeIn(tween(380)) + scaleIn(tween(380), initialScale = 0.94f)) togetherWith
                (slideOutHorizontally(tween(260)) { -it * dir / 3 } + fadeOut(tween(220)))
        },
    ) { i -> cards.getOrNull(i)?.let { content(it) } }
}

private fun gradientFor(card: StoryCard): List<Color> = when (card) {
    is StoryCard.Intro -> listOf(Color(0xFF1B2A5E), Color(0xFF6C3A8C), Color(0xFFB0457C))
    is StoryCard.CategorySplit -> listOf(Color(0xFF102A43), Color(0xFF24577A))
    is StoryCard.Peak -> listOf(Color(0xFF4A1C2C), Color(0xFFB4462F))
    is StoryCard.Rhythm -> listOf(Color(0xFF0E3B43), Color(0xFF1B6B5A))
    is StoryCard.TopList -> when (card.domain) {
        StoryCard.Domain.GAMES -> listOf(Color(0xFF1F2E6E), Color(0xFF3C5BD6))
        StoryCard.Domain.ANIME, StoryCard.Domain.MANGA -> listOf(Color(0xFF5B1E46), Color(0xFFB83B6E))
        StoryCard.Domain.HABITS -> listOf(Color(0xFF3B4A12), Color(0xFF7A8F1F))
        else -> listOf(Color(0xFF0F4D33), Color(0xFF1FA36A))
    }
    is StoryCard.Genres -> listOf(Color(0xFF2E1F5E), Color(0xFF7B4FD6))
    is StoryCard.Fact -> listOf(Color(0xFF5A3A0B), Color(0xFFB8761F))
    is StoryCard.Soundtrack -> listOf(Color(0xFF2B1C55), Color(0xFF1FA36A))
    is StoryCard.Streak -> listOf(Color(0xFF6B2A0B), Color(0xFFE0782A))
    is StoryCard.FriendsRank -> listOf(Color(0xFF0B3B5A), Color(0xFF2A8FB8))
    is StoryCard.FriendsMatch -> listOf(Color(0xFF5E1240), Color(0xFFE0558E))
    is StoryCard.FriendsShared -> listOf(Color(0xFF14403A), Color(0xFF3CB089))
    is StoryCard.Outro -> listOf(Color(0xFF1C1F26), Color(0xFF3A2F5C), Color(0xFF6C3A8C))
}

private fun emojiFor(card: StoryCard): String = when (card) {
    is StoryCard.Intro -> "✨"
    is StoryCard.CategorySplit -> "🧭"
    is StoryCard.Peak -> "🔥"
    is StoryCard.Rhythm -> "🕰️"
    is StoryCard.TopList -> when (card.domain) {
        StoryCard.Domain.GAMES -> "🎮"
        StoryCard.Domain.ANIME -> "📺"
        StoryCard.Domain.MANGA -> "📖"
        StoryCard.Domain.HABITS -> "🌱"
        else -> "🎧"
    }
    is StoryCard.Genres -> "🏷️"
    is StoryCard.Fact -> "💡"
    is StoryCard.Soundtrack -> "🎼"
    is StoryCard.Streak -> "📅"
    is StoryCard.FriendsRank -> "🏆"
    is StoryCard.FriendsMatch -> "💞"
    is StoryCard.FriendsShared -> "🤝"
    is StoryCard.Outro -> "👋"
}

/** Фон карточки: градиент и медленно плывущие светлые пятна. */
@Composable
private fun StoryBackground(colors: List<Color>, live: Boolean) {
    val t = if (live) rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(14_000, easing = LinearEasing), RepeatMode.Restart)).value else 0.2f
    Canvas(Modifier.fillMaxSize()) {
        drawRect(Brush.linearGradient(colors, start = Offset.Zero, end = Offset(size.width, size.height)))
        val a = 2 * PI * t
        listOf(Triple(0.2f, 0.25f, 0.55f), Triple(0.85f, 0.7f, 0.45f), Triple(0.5f, 1.0f, 0.6f)).forEachIndexed { i, (x, y, r) ->
            val cx = size.width * (x + 0.08f * cos(a + i * 2.1).toFloat())
            val cy = size.height * (y + 0.06f * sin(a + i * 1.7).toFloat())
            val rad = size.minDimension * r
            drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.16f), Color.Transparent), Offset(cx, cy), rad), rad, Offset(cx, cy))
        }
    }
}

@Composable
private fun StoryFrame(card: StoryCard, modifier: Modifier, actions: StoryActions, live: Boolean) {
    Box(modifier.clip(RoundedCornerShape(24.dp))) {
        StoryBackground(gradientFor(card), live)
        Text(emojiFor(card), Modifier.align(Alignment.TopEnd).padding(18.dp), fontSize = 30.sp)
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)) {
            StoryContent(card, actions, live)
        }
    }
}

/** Появление элементов по очереди: [order] — номер элемента на карточке. */
@Composable
private fun Reveal(order: Int, live: Boolean, content: @Composable () -> Unit) {
    val a = remember { Animatable(if (live) 0f else 1f) }
    LaunchedEffect(Unit) { if (live) { delay(140L * order); a.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) } }
    Box(Modifier.graphicsLayer { alpha = a.value; translationY = (1 - a.value) * 36f }) { content() }
}

/** Часы, которые «набегают» от нуля. */
@Composable
private fun CountUp(ms: Long, live: Boolean, format: (Long) -> String = { Fmt.hours(it) }) {
    val a = remember(ms) { Animatable(if (live) 0f else 1f) }
    LaunchedEffect(ms) { if (live) a.animateTo(1f, tween(1200, easing = FastOutSlowInEasing)) }
    Big(format((ms * a.value).toLong()))
}

@Composable
private fun Big(text: String) = Text(text, color = Color.White, fontSize = 44.sp, lineHeight = 48.sp, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.displaySmall)

@Composable
private fun Caption(text: String) = Text(text, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.titleMedium)

/** Топ на карточке: номер, название, время; строка открывает страницу. */
@Composable
private fun StoryTop(items: List<Ranked>, live: Boolean, startOrder: Int, value: (Ranked) -> String = { Fmt.hours(it.valueMs) }, onOpen: ((Ranked) -> Unit)?) {
    val max = items.maxOfOrNull { it.valueMs }?.coerceAtLeast(1) ?: 1
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEachIndexed { i, r ->
            Reveal(startOrder + i, live) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(if (onOpen != null) Modifier.clickable { onOpen(r) } else Modifier)
                        .background(Color.White.copy(alpha = 0.08f)).padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}", Modifier.width(26.dp), color = Color.White.copy(alpha = 0.6f), fontWeight = FontWeight.Bold)
                        Text(r.name, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal)
                        Text(value(r), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.bodySmall)
                    }
                    Box(Modifier.padding(start = 26.dp, top = 4.dp).fillMaxWidth().height(3.dp).background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(2.dp))) {
                        Box(Modifier.fillMaxWidth(r.valueMs.toFloat() / max).height(3.dp).background(Color.White.copy(alpha = 0.75f), RoundedCornerShape(2.dp)))
                    }
                }
            }
        }
    }
}

@Composable
private fun StoryContent(card: StoryCard, actions: StoryActions, live: Boolean) {
    when (card) {
        is StoryCard.Intro -> {
            Reveal(0, live) { Caption("Ваш ${card.periodLabel}") }
            Reveal(1, live) { CountUp(card.totalMs, live) }
            Reveal(2, live) { Caption("отслеженной активности за ${Fmt.plural(card.activeDays.toLong(), "день", "дня", "дней")}") }
            Reveal(3, live) { Caption("В среднем ${Fmt.hours(card.totalMs / card.activeDays.coerceAtLeast(1))} в активный день") }
        }
        is StoryCard.CategorySplit -> {
            Reveal(0, live) { Caption("Куда ушло время") }
            Reveal(1, live) { DonutChart(card.totals.map { (c, ms) -> Slice(Fmt.category(c), CategoryColors.of(c), ms.toFloat(), Fmt.hours(ms)) }, "", "") }
            Reveal(2, live) { Caption("Больше всего — ${Fmt.category(card.totals.first().first).lowercase()}") }
        }
        is StoryCard.Peak -> {
            card.month?.let {
                Reveal(0, live) { Caption("Самый насыщенный месяц") }
                Reveal(1, live) { Big(Fmt.monthKey(it.first)) }
                Reveal(2, live) { CountUp(it.second, live) }
            }
            card.day?.let { Reveal(3, live) { Caption("Рекордный день — ${Fmt.date(it.first)}: ${Fmt.hours(it.second)}") } }
        }
        is StoryCard.Rhythm -> {
            Reveal(0, live) { Caption("Ваш ритм") }
            Reveal(1, live) { Big("${Fmt.weekdays[card.peakDayOfWeek].replaceFirstChar { it.uppercase() }}, ${card.peakHour}:00") }
            Reveal(2, live) { WeekHourHeatmap(card.heatmap, Color.White) }
            if (card.nightOwlShare > 0.15) Reveal(3, live) { Caption("${(card.nightOwlShare * 100).toInt()}% активности — после полуночи. Сова!") }
        }
        is StoryCard.TopList -> {
            Reveal(0, live) {
                Caption(
                    when (card.domain) {
                        StoryCard.Domain.GAMES -> "Игры периода"
                        StoryCard.Domain.ARTISTS -> "Ваши артисты"
                        StoryCard.Domain.TRACKS -> "Треки на повторе"
                        StoryCard.Domain.ALBUMS -> "Альбомы"
                        StoryCard.Domain.PLAYLISTS -> "Плейлисты"
                        StoryCard.Domain.ANIME -> "Аниме"
                        StoryCard.Domain.MANGA -> "Манга"
                        StoryCard.Domain.HABITS -> "Привычки"
                        StoryCard.Domain.MUSIC_GENRES -> "Жанры"
                    },
                )
            }
            card.items.firstOrNull()?.let { Reveal(1, live) { Big(it.name) } }
            val linkable = card.domain !in setOf(StoryCard.Domain.PLAYLISTS, StoryCard.Domain.HABITS, StoryCard.Domain.MUSIC_GENRES)
            StoryTop(card.items, live, 2, onOpen = if (linkable) { r -> actions.openRanked(card.domain, r) } else null)
            if (linkable) Reveal(8, live) { Text("Нажмите на строку — откроется страница", color = Color.White.copy(alpha = 0.55f), style = MaterialTheme.typography.labelSmall) }
        }
        is StoryCard.Genres -> {
            Reveal(0, live) { Caption(if (card.domain == StoryCard.Domain.GAMES) "Игровые жанры" else "Жанры") }
            val total = card.items.sumOf { it.valueMs }.coerceAtLeast(1)
            card.items.forEachIndexed { i, g ->
                Reveal(1 + i, live) {
                    Row(Modifier.clickable { actions.openGenre(card.domain, g.name) }, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(g.name, color = Color.White, fontSize = (34 - i * 4).sp, fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                        Text("${g.valueMs * 100 / total}%", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
        }
        is StoryCard.Soundtrack -> {
            Reveal(0, live) { Caption("Саундтрек к «${card.soundtrack.title}»") }
            card.soundtrack.artists.firstOrNull()?.let { Reveal(1, live) { Big(it.name) } }
            Reveal(2, live) { Caption("звучал фоном ${Fmt.hours(card.soundtrack.artists.first().valueMs)} ваших сессий") }
            card.soundtrack.genres.firstOrNull()?.let { Reveal(3, live) { Caption("Главный жанр под эту игру — ${it.name}") } }
        }
        is StoryCard.Streak -> {
            Reveal(0, live) { Caption("Самая длинная серия") }
            Reveal(1, live) { Big(Fmt.plural(card.streak.longestDays.toLong(), "день", "дня", "дней")) }
            Reveal(2, live) { Caption("подряд — «${card.streak.name}»") }
        }
        is StoryCard.Fact -> {
            Reveal(0, live) { Caption("А знаете ли вы") }
            Reveal(1, live) { Text(card.fact.text, color = Color.White, fontSize = 30.sp, lineHeight = 36.sp) }
        }
        is StoryCard.FriendsRank -> {
            Reveal(0, live) { Caption("Среди друзей") }
            Reveal(1, live) { Big(if (card.place == 1) "Вы — №1!" else "Вы на ${card.place}-м месте") }
            val max = card.board.first().second.coerceAtLeast(1)
            card.board.take(6).forEachIndexed { i, (u, ms) ->
                Reveal(2 + i, live) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(listOf("🥇", "🥈", "🥉").getOrElse(i) { "${i + 1}" }, Modifier.width(28.dp), color = Color.White)
                        Text(u, Modifier.width(90.dp), color = Color.White, fontWeight = if (u == "Вы") FontWeight.Bold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Box(Modifier.weight(1f).height(10.dp).background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(5.dp))) {
                            Box(Modifier.fillMaxWidth(ms.toFloat() / max).height(10.dp).background(Color.White.copy(alpha = if (u == "Вы") 0.95f else 0.55f), RoundedCornerShape(5.dp)))
                        }
                        Text(Fmt.hoursShort(ms), color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
        is StoryCard.FriendsMatch -> {
            Reveal(0, live) { Caption("Ваш человек по вкусу") }
            Reveal(1, live) { Big(card.nick) }
            Reveal(2, live) { CountUp((card.match * 1000).toLong(), live) { "${it / 10}% общего" } }
            if (card.common.isNotEmpty()) {
                Reveal(3, live) { Caption("Вас объединяют:") }
                card.common.forEachIndexed { i, n ->
                    Reveal(4 + i, live) {
                        Text(
                            "• $n", color = Color.White, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.openShared(n, null) }.padding(4.dp),
                        )
                    }
                }
            }
        }
        is StoryCard.FriendsShared -> {
            Reveal(0, live) { Caption("Что объединяет компанию") }
            Reveal(1, live) {
                Text(
                    card.name, color = Color.White, fontSize = 40.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.openShared(card.name, card.ref) },
                )
            }
            Reveal(2, live) { Caption("в топе у ${card.byUser.size} из ${card.total}") }
            card.byUser.entries.sortedByDescending { it.value }.forEachIndexed { i, (u, ms) ->
                Reveal(3 + i, live) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(8.dp).background(Color.White.copy(alpha = if (u == "Вы") 1f else 0.5f), CircleShape))
                        Text(u, color = Color.White, modifier = Modifier.weight(1f))
                        Text(Fmt.hours(ms), color = Color.White.copy(alpha = 0.85f))
                    }
                }
            }
        }
        is StoryCard.Outro -> {
            Reveal(0, live) { Caption("Коротко о периоде") }
            listOfNotNull(card.topGame?.let { "🎮 ${it.name}" }, card.topArtist?.let { "🎧 ${it.name}" }, card.topAnime?.let { "📺 ${it.name}" }, card.topHabit?.let { "🌱 ${it.name}" })
                .forEachIndexed { i, s -> Reveal(1 + i, live) { Text(s, color = Color.White, fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) } }
            Reveal(6, live) { Big("До встречи в следующих итогах") }
            Reveal(7, live) {
                TextButton(onClick = actions.replay) { Text("↺ Посмотреть ещё раз", color = Color.White) }
            }
        }
    }
}
