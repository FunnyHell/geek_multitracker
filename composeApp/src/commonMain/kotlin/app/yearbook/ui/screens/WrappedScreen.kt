package app.yearbook.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.yearbook.analytics.StoryCard
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.EmptyHint
import app.yearbook.ui.Fmt
import app.yearbook.ui.PeriodBar
import app.yearbook.ui.WidthClass
import app.yearbook.ui.charts.DonutChart
import app.yearbook.ui.charts.RankList
import app.yearbook.ui.charts.Slice
import app.yearbook.ui.charts.WeekHourHeatmap
import app.yearbook.ui.theme.CategoryColors
import kotlinx.coroutines.delay

private const val AUTO_ADVANCE_MS = 7_000

@Composable
fun WrappedScreen(vm: AppViewModel, width: WidthClass) {
    val dashboard by vm.dashboard.collectAsState()
    val cards = dashboard?.cards.orEmpty()
    var index by remember(cards) { mutableIntStateOf(0) }
    var paused by remember { mutableStateOf(false) }
    var progress by remember(index, cards) { mutableFloatStateOf(0f) }
    val focus = remember { FocusRequester() }

    LaunchedEffect(index, cards, paused) {
        if (cards.isEmpty() || paused) return@LaunchedEffect
        val step = 50L
        while (progress < 1f) { delay(step); progress += step.toFloat() / AUTO_ADVANCE_MS }
        if (index < cards.lastIndex) index++
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }

    fun go(delta: Int) { index = (index + delta).coerceIn(0, (cards.size - 1).coerceAtLeast(0)) }

    Column(
        Modifier.fillMaxSize().padding(12.dp).focusRequester(focus).focusable().onKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onKeyEvent false
            when (e.key) {
                Key.DirectionRight, Key.Spacebar -> { go(1); true }
                Key.DirectionLeft -> { go(-1); true }
                else -> false
            }
        },
    ) {
        PeriodBar(vm)
        if (cards.isEmpty()) { EmptyHint("Недостаточно данных для итогов за этот период."); return@Column }
        // Сегменты прогресса как в «историях».
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            cards.indices.forEach { i ->
                LinearProgressIndicator(
                    progress = { if (i < index) 1f else if (i == index) progress.coerceIn(0f, 1f) else 0f },
                    modifier = Modifier.weight(1f).height(3.dp),
                    drawStopIndicator = {},
                )
            }
        }
        val compact = width == WidthClass.COMPACT
        BoxWithConstraints(
            Modifier.fillMaxSize()
                .pointerInput(cards) {
                    detectTapGestures(
                        onPress = { paused = true; tryAwaitRelease(); paused = false },
                        onTap = { o -> if (o.x < size.width / 3) go(-1) else go(1) },
                    )
                }
                .pointerInput(cards) {
                    // Колесо мыши / тачпад на десктопе: одна карточка на «щелчок».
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
                StoryPager(cards, index) { StoryFrame(it, Modifier.fillMaxSize()) }
            } else {
                // Широкий экран: текущая карточка по центру, соседние — уменьшенные по бокам.
                Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                    cards.getOrNull(index - 1)?.let { StoryFrame(it, Modifier.fillMaxHeight(0.75f).aspectRatio(9f / 16f).scale(0.9f).alpha(0.35f)) }
                    Spacer(Modifier.padding(8.dp))
                    StoryPager(cards, index) { StoryFrame(it, Modifier.fillMaxHeight().aspectRatio(9f / 16f).widthIn(max = 520.dp)) }
                    Spacer(Modifier.padding(8.dp))
                    cards.getOrNull(index + 1)?.let { StoryFrame(it, Modifier.fillMaxHeight(0.75f).aspectRatio(9f / 16f).scale(0.9f).alpha(0.35f)) }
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
            (slideInHorizontally(tween(350)) { it * dir / 4 } + fadeIn(tween(350))) togetherWith
                (slideOutHorizontally(tween(250)) { -it * dir / 4 } + fadeOut(tween(250)))
        },
    ) { i -> cards.getOrNull(i)?.let { content(it) } }
}

private fun gradientFor(card: StoryCard): List<Color> = when (card) {
    is StoryCard.Intro -> listOf(Color(0xFF243B6B), Color(0xFF6C3A8C))
    is StoryCard.Rhythm -> listOf(Color(0xFF0E3B43), Color(0xFF1B6B5A))
    is StoryCard.TopList -> when (card.domain) {
        StoryCard.Domain.GAMES -> listOf(Color(0xFF1F2E6E), Color(0xFF3C5BD6))
        StoryCard.Domain.ANIME, StoryCard.Domain.MANGA -> listOf(Color(0xFF5B1E46), Color(0xFFB83B6E))
        StoryCard.Domain.HABITS -> listOf(Color(0xFF3B4A12), Color(0xFF7A8F1F))
        else -> listOf(Color(0xFF0F4D33), Color(0xFF1FA36A))
    }
    is StoryCard.Fact -> listOf(Color(0xFF5A3A0B), Color(0xFFB8761F))
    is StoryCard.Soundtrack -> listOf(Color(0xFF2B1C55), Color(0xFF1FA36A))
    else -> listOf(Color(0xFF1C1F26), Color(0xFF39414F))
}

@Composable
private fun StoryFrame(card: StoryCard, modifier: Modifier) {
    Box(
        modifier.clip(RoundedCornerShape(24.dp)).background(Brush.linearGradient(gradientFor(card))).padding(24.dp),
    ) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
            StoryContent(card)
        }
    }
}

@Composable
private fun Big(text: String) = Text(text, color = Color.White, fontSize = 44.sp, lineHeight = 48.sp, style = MaterialTheme.typography.displaySmall)

@Composable
private fun Caption(text: String) = Text(text, color = Color.White.copy(alpha = 0.85f), style = MaterialTheme.typography.titleMedium)

@Composable
private fun StoryContent(card: StoryCard) {
    when (card) {
        is StoryCard.Intro -> {
            Caption("Ваш ${card.periodLabel}")
            Big(Fmt.hours(card.totalMs))
            Caption("отслеженной активности за ${Fmt.plural(card.activeDays.toLong(), "день", "дня", "дней")}")
        }
        is StoryCard.CategorySplit -> {
            Caption("Куда ушло время")
            DonutChart(card.totals.map { (c, ms) -> Slice(Fmt.category(c), CategoryColors.of(c), ms.toFloat(), Fmt.hours(ms)) }, "", "")
            Caption("Больше всего — ${Fmt.category(card.totals.first().first).lowercase()}")
        }
        is StoryCard.Peak -> {
            card.month?.let { Caption("Самый насыщенный месяц"); Big(Fmt.monthKey(it.first)); Caption(Fmt.hours(it.second)) }
            card.day?.let { Caption("Рекордный день — ${Fmt.date(it.first)}: ${Fmt.hours(it.second)}") }
        }
        is StoryCard.Rhythm -> {
            Caption("Ваш ритм")
            Big("${Fmt.weekdays[card.peakDayOfWeek].replaceFirstChar { it.uppercase() }}, ${card.peakHour}:00")
            WeekHourHeatmap(card.heatmap, Color.White)
            if (card.nightOwlShare > 0.15) Caption("${(card.nightOwlShare * 100).toInt()}% активности — после полуночи. Сова!")
        }
        is StoryCard.TopList -> {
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
            card.items.firstOrNull()?.let { Big(it.name) }
            RankList(card.items, Color.White.copy(alpha = 0.9f))
        }
        is StoryCard.Genres -> {
            Caption(if (card.domain == StoryCard.Domain.GAMES) "Игровые жанры" else "Жанры")
            card.items.forEach { Text(it.name, color = Color.White, fontSize = 28.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        is StoryCard.Soundtrack -> {
            Caption("Саундтрек к «${card.soundtrack.title}»")
            card.soundtrack.artists.firstOrNull()?.let { Big(it.name) }
            Caption("звучал фоном ${Fmt.hours(card.soundtrack.artists.first().valueMs)} ваших сессий")
            card.soundtrack.genres.firstOrNull()?.let { Caption("Главный жанр под эту игру — ${it.name}") }
        }
        is StoryCard.Streak -> {
            Caption("Самая длинная серия")
            Big(Fmt.plural(card.streak.longestDays.toLong(), "день", "дня", "дней"))
            Caption("подряд — «${card.streak.name}»")
        }
        is StoryCard.Fact -> { Caption("А знаете ли вы"); Text(card.fact.text, color = Color.White, fontSize = 30.sp, lineHeight = 36.sp) }
        is StoryCard.Outro -> {
            Caption("Коротко о периоде")
            card.topGame?.let { Caption("Игра: ${it.name}") }
            card.topArtist?.let { Caption("Артист: ${it.name}") }
            card.topAnime?.let { Caption("Аниме: ${it.name}") }
            card.topHabit?.let { Caption("Привычка: ${it.name}") }
            Big("До встречи в следующих итогах")
        }
    }
}
