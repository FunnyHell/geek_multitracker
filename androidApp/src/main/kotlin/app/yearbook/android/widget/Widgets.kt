package app.yearbook.android.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.Button
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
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
import app.yearbook.collector.mal.MalListService
import app.yearbook.core.Calendar
import app.yearbook.core.Period
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.ui.Fmt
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

@Composable
private fun Card(content: @Composable () -> Unit) {
    Box(
        GlanceModifier.fillMaxSize().background(GlanceTheme.colors.widgetBackground).cornerRadius(20.dp).padding(14.dp)
            .clickable(actionStartActivity<MainActivity>()),
    ) { content() }
}

@Composable
private fun Title(text: String) = Text(text, style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 12.sp))

@Composable
private fun Body(text: String, bold: Boolean = false, size: Int = 14) = Text(
    text,
    maxLines = 1,
    style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = size.sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal),
)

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
        today.totalsByCategory.filterValues { it > 0 }.toList().sortedByDescending { it.second }.take(4),
    )
}

class SummaryWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val s = withContext(Dispatchers.IO) { runCatching { summary(context) }.getOrNull() }
        provideContent {
            GlanceTheme {
                Card {
                    Column(GlanceModifier.fillMaxSize()) {
                        Title("Сегодня")
                        Body(if (s == null) "—" else Fmt.hours(s.today), bold = true, size = 24)
                        Spacer(GlanceModifier.height(6.dp))
                        s?.top?.forEach { (c, ms) ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth()) {
                                Box(GlanceModifier.size(8.dp).cornerRadius(2.dp).background(ColorProvider(CategoryColors.of(c)))) {}
                                Spacer(GlanceModifier.width(6.dp))
                                Text(Fmt.category(c), modifier = GlanceModifier.defaultWeight(), style = TextStyle(color = GlanceTheme.colors.onSurface, fontSize = 13.sp))
                                Text(Fmt.hours(ms), style = TextStyle(color = GlanceTheme.colors.onSurfaceVariant, fontSize = 13.sp))
                            }
                        }
                        if (s != null && s.top.isEmpty()) Title("Пока ничего не отмечено")
                        Spacer(GlanceModifier.defaultWeight())
                        Title(if (s == null) "" else "За 7 дней: ${Fmt.hours(s.week)}")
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
        "SELECT id, name, color_argb FROM habit WHERE is_deleted = 0 AND is_archived = 0 AND unit = 'TIME' ORDER BY sort_order, name LIMIT 5",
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
                        Title("Привычки")
                        if (rows.isEmpty()) Body("Создайте привычку с учётом времени")
                        rows.forEach { h ->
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
                                Button(
                                    if (h.runningSession != null) "■ Стоп" else "▶ Старт",
                                    onClick = actionRunCallback<ToggleHabitAction>(actionParametersOf(habitKey to h.id)),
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
    val local = MalListService(OfflineMal, g.ingest, g.sql) { "" }
    return (local.list(MediaKind.ANIME).filter { it.status == MalListStatus.WATCHING } +
        local.list(MediaKind.MANGA).filter { it.status == MalListStatus.READING })
        .sortedByDescending { it.updatedAtMs }.take(4)
}

private object OfflineMal : app.yearbook.collector.mal.MalApi {
    override suspend fun me() = error("offline")
    override suspend fun animeList() = emptyList<app.yearbook.collector.mal.MalEntry>()
    override suspend fun mangaList() = emptyList<app.yearbook.collector.mal.MalEntry>()
}

class PlusOneAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val mediaId = parameters[mediaKey] ?: return
        val kind = parameters[kindKey]?.let(MediaKind::valueOf) ?: return
        withContext(Dispatchers.IO) {
            val g = graph(context)
            val service = g.malList() ?: return@withContext
            val item = service.list(kind).firstOrNull { it.mediaId == mediaId } ?: return@withContext
            runCatching { service.addProgress(item, 1) }
        }
        refreshWidgets(context)
    }
}

class MediaWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val items = withContext(Dispatchers.IO) { runCatching { inProgress(context) }.getOrDefault(emptyList()) }
        val connected = withContext(Dispatchers.IO) { runCatching { graph(context).malList() != null }.getOrDefault(false) }
        provideContent {
            GlanceTheme {
                Card {
                    Column(GlanceModifier.fillMaxSize()) {
                        Title("Смотрю и читаю")
                        if (items.isEmpty()) Body(if (connected) "Нет тайтлов в процессе" else "Войдите в MyAnimeList в приложении")
                        items.forEach { m ->
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = GlanceModifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Column(GlanceModifier.defaultWeight()) {
                                    Body(m.title)
                                    val unit = if (m.kind == MediaKind.ANIME) "серия" else "глава"
                                    val total = if (m.kind == MediaKind.ANIME) m.totalEpisodes else m.totalChapters
                                    Title("$unit ${m.progress}${total?.let { " из $it" } ?: ""}")
                                }
                                if (connected) Button("+1", onClick = actionRunCallback<PlusOneAction>(actionParametersOf(mediaKey to m.mediaId, kindKey to m.kind.name)))
                            }
                        }
                    }
                }
            }
        }
    }
}

class MediaWidgetReceiver : GlanceAppWidgetReceiver() { override val glanceAppWidget: GlanceAppWidget = MediaWidget() }
