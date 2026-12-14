package app.yearbook.android.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.Button
import androidx.glance.ButtonDefaults
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.currentState
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import app.yearbook.analytics.StatsCalculator
import app.yearbook.android.MainActivity
import app.yearbook.android.TimerService
import app.yearbook.android.YearbookApplication
import app.yearbook.collector.mal.MalListItem
import app.yearbook.core.Calendar
import app.yearbook.core.Period
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ui.Fmt
import app.yearbook.ui.theme.Palette
import app.yearbook.ui.theme.CategoryColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/*
 * Виджеты рабочего стола (Glance). Данные читаются из той же БД при обновлении виджета:
 * система обновляет их раз в 30 минут (updatePeriodMillis), фоновый сбор и действия — сразу.
 * Своего фонового цикла у виджетов нет — батарею они не тратят.
 */

private fun graph(context: Context) = (context.applicationContext as YearbookApplication).graph

/** Обновить все виджеты (после сбора данных, таймера или +1 серии). */
suspend fun refreshWidgets(context: Context) {
    runCatching { SummaryWidget().updateAll(context) }
    runCatching { HabitsWidget().updateAll(context) }
    runCatching { MediaWidget().updateAll(context) }
}

/** Вид и цвета этого виджета. Читаются из его состояния внутри композиции: после настройки он перерисуется сразу. */
private class Look(val style: WidgetStyle, val colors: WidgetColors) {
    fun sp(size: Int) = (size * style.text / 100f).sp
}

private val LocalLook = staticCompositionLocalOf<Look> { error("Вид виджета не задан") }

@Composable
private fun Card(content: @Composable () -> Unit) {
    val style = WidgetStyle.of(currentState<Preferences>())
    val context = LocalContext.current
    val look = remember(style, context) { Look(style, WidgetColors(context, style)) }
    CompositionLocalProvider(LocalLook provides look) {
        Box(
            GlanceModifier.fillMaxSize().background(look.colors.background).cornerRadius(style.radius.dp).padding(14.dp)
                .clickable(actionStartActivity<MainActivity>()),
        ) { content() }
    }
}

@Composable
private fun Title(text: String) = Text(text, style = TextStyle(color = LocalLook.current.colors.dim, fontSize = LocalLook.current.sp(12)))

/** Заголовок виджета — его можно убрать. */
@Composable
private fun Header(text: String) { if (LocalLook.current.style.title) Title(text) }

/** Крупное число красится в цвет выбранной палитры: иначе у сводки её не видно. */
@Composable
private fun Body(text: String, bold: Boolean = false, size: Int = 14) = Text(
    text,
    maxLines = 1,
    style = TextStyle(color = LocalLook.current.run { if (size > 14 && style.palette != Palette.DYNAMIC) colors.accent else colors.text }, fontSize = LocalLook.current.sp(size), fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal),
)

@Composable
private fun Action(text: String, onClick: Action) {
    val c = LocalLook.current.colors
    Button(text, onClick = onClick, colors = ButtonDefaults.buttonColors(c.accent, c.onAccent), style = TextStyle(fontSize = LocalLook.current.sp(14)))
}

// ---------------------------------------------------------------- Сегодня / неделя

private data class Summary(val today: Long, val week: Long, val top: List<Pair<ActivityCategory, Long>>)

private fun summary(context: Context): Summary {
    val g = graph(context)
    val now = g.clock.nowMs()
    val offset = g.clock.utcOffsetMinutes(now)
    val dayStart = Calendar.startOfDayUtc(Calendar.localDate(now, offset), offset)
    val today = StatsCalculator.compute(g.analytics.load(Period(dayStart, dayStart + Calendar.DAY_MS, "today", offset)))
    val week = StatsCalculator.compute(g.analytics.load(Period(dayStart - 6 * Calendar.DAY_MS, dayStart + Calendar.DAY_MS, "week", offset)))
    return Summary(
        today.totalTrackedMs, week.totalTrackedMs,
        today.totalsByCategory.filterValues { it > 0 }.toList().sortedByDescending { it.second }.take(WidgetStyle.MAX_ROWS),
    )
}

class SummaryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val s = withContext(Dispatchers.IO) { runCatching { summary(context) }.getOrNull() }
        provideContent {
            GlanceTheme {
                Card {
                    Column(GlanceModifier.fillMaxSize()) {
                        Header("Сегодня")
                        Body(if (s == null) "—" else Fmt.hours(s.today), bold = true, size = 24)
                        Spacer(GlanceModifier.height(6.dp))
                        // Своя колонка: Glance рисует не больше 10 элементов в одной, и итог внизу пропал бы.
                        Column {
                            s?.top?.take(LocalLook.current.style.rows)?.forEach { (c, ms) ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
                                    Box(GlanceModifier.size(8.dp).cornerRadius(2.dp).background(ColorProvider(CategoryColors.of(c)))) {}
                                    Spacer(GlanceModifier.width(6.dp))
                                    Text(Fmt.category(c), modifier = GlanceModifier.defaultWeight(), maxLines = 1, style = TextStyle(color = LocalLook.current.colors.text, fontSize = LocalLook.current.sp(13)))
                                    Text(Fmt.hours(ms), style = TextStyle(color = LocalLook.current.colors.dim, fontSize = LocalLook.current.sp(13)))
                                }
                            }
                        }
                        if (s != null && s.top.isEmpty()) Title("Пока ничего не отмечено")
                        Spacer(GlanceModifier.defaultWeight())
                        if (s != null && LocalLook.current.style.week) Title("За 7 дней: ${Fmt.hours(s.week)}")
                    }
                }
            }
        }
    }
}

class SummaryWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = SummaryWidget() }

// ---------------------------------------------------------------- Привычки: таймер старт/стоп

private val habitKey = ActionParameters.Key<String>("habit")

private data class HabitRow(val id: String, val name: String, val color: Long, val runningSession: String?, val startedAt: Long?)

private fun habitRows(context: Context): List<HabitRow> {
    val g = graph(context)
    val running = g.habits.runningTimers().associateBy { it.habitId }
    return g.sql.query(
        "SELECT id, name, color_argb FROM habit WHERE is_deleted = 0 AND is_archived = 0 AND unit = 'TIME' ORDER BY sort_order, name LIMIT ${WidgetStyle.MAX_ROWS}",
    ) { HabitRow(it.string(0)!!, it.string(1)!!, it.long(2)!!, null, null) }
        .map { h -> running[h.id]?.let { h.copy(runningSession = it.sessionId, startedAt = it.startedAt) } ?: h }
}

class ToggleHabitAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val habitId = parameters[habitKey] ?: return
        withContext(Dispatchers.IO) {
            val g = graph(context)
            val session = g.habits.runningTimers().firstOrNull { it.habitId == habitId }
            if (session != null) g.habits.stop(session.sessionId) else g.habits.start(habitId)
            TimerService.sync(context, g.habits.runningTimers())
        }
        refreshWidgets(context)
    }
}

class HabitsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val rows = withContext(Dispatchers.IO) { runCatching { habitRows(context) }.getOrDefault(emptyList()) }
        val offset = graph(context).clock.utcOffsetMinutes(System.currentTimeMillis())
        provideContent {
            GlanceTheme {
                Card {
                    Column(GlanceModifier.fillMaxSize()) {
                        Header("Привычки")
                        if (rows.isEmpty()) Body("Создайте привычку с учётом времени")
                        rows.take(LocalLook.current.style.rows).forEach { h ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Box(GlanceModifier.size(10.dp).cornerRadius(5.dp).background(ColorProvider(Color(h.color)))) {}
                                Spacer(GlanceModifier.width(8.dp))
                                Column(GlanceModifier.defaultWeight()) {
                                    Body(h.name)
                                    h.startedAt?.let {
                                        val hm = Calendar.localMs(it, offset).let { l -> ((l / 3_600_000) % 24).toString().padStart(2, '0') + ":" + ((l / 60_000) % 60).toString().padStart(2, '0') }
                                        Title("идёт с $hm")
                                    }
                                }
                                Action(
                                    if (h.runningSession != null) "■ Стоп" else "▶ Старт",
                                    actionRunCallback<ToggleHabitAction>(actionParametersOf(habitKey to h.id)),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

class HabitsWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = HabitsWidget() }

// ---------------------------------------------------------------- Аниме и манга: +1 серия/глава

private val mediaKey = ActionParameters.Key<String>("media")
private val kindKey = ActionParameters.Key<String>("kind")

private fun inProgress(context: Context): List<MalListItem> {
    val g = graph(context)
    val local = g.malListOffline()
    return (local.list(MediaKind.ANIME).filter { it.status == MalListStatus.WATCHING } +
        local.list(MediaKind.MANGA).filter { it.status == MalListStatus.READING })
        .sortedByDescending { it.updatedAtMs }.take(WidgetStyle.MAX_ROWS)
}

class PlusOneAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val mediaId = parameters[mediaKey] ?: return
        val kind = parameters[kindKey]?.let(MediaKind::valueOf) ?: return
        withContext(Dispatchers.IO) {
            val g = graph(context)
            val service = g.malList()
            val item = service.list(kind).firstOrNull { it.mediaId == mediaId } ?: return@withContext
            runCatching { service.addProgress(item, 1) }
        }
        refreshWidgets(context)
    }
}

class MediaWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val items = withContext(Dispatchers.IO) { runCatching { inProgress(context) }.getOrDefault(emptyList()) }
        provideContent {
            GlanceTheme {
                Card {
                    Column(GlanceModifier.fillMaxSize()) {
                        Header("Смотрю и читаю")
                        if (items.isEmpty()) Body("Нет тайтлов в процессе")
                        items.take(LocalLook.current.style.rows).forEach { m ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Column(GlanceModifier.defaultWeight()) {
                                    Body(m.title)
                                    val unit = if (m.kind == MediaKind.ANIME) "серия" else "глава"
                                    val total = if (m.kind == MediaKind.ANIME) m.totalEpisodes else m.totalChapters
                                    Title("$unit ${m.progress}${total?.let { " из $it" } ?: ""}")
                                }
                                Action("+1", actionRunCallback<PlusOneAction>(actionParametersOf(mediaKey to m.mediaId, kindKey to m.kind.name)))
                            }
                        }
                    }
                }
            }
        }
    }
}

class MediaWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = MediaWidget() }
