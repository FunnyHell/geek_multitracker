package app.yearbook.android.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.RemoteViews
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.glance.GlanceId
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.runComposition
import androidx.glance.appwidget.state.getAppWidgetState
import androidx.glance.appwidget.state.updateAppWidgetState
import androidx.lifecycle.lifecycleScope
import app.yearbook.android.YearbookApplication
import app.yearbook.ui.theme.Palette
import app.yearbook.ui.theme.ThemeMode
import app.yearbook.ui.theme.YearbookTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Вид одного виджета. Открывает его сама система: долгое нажатие на виджет → «Настроить» (карандаш).
 * Превью — тот же виджет с теми же данными, нарисованный тем же кодом, а не его имитация.
 */
class WidgetConfigActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        // Закрыли без «Готово» — при добавлении виджет не ставится, при перенастройке остаётся прежним.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        val widget = AppWidgetManager.getInstance(this).getAppWidgetInfo(id)?.provider?.takeIf { it.packageName == packageName }?.let {
            when (it.className) {
                SummaryWidgetReceiver::class.java.name -> SummaryWidget()
                HabitsWidgetReceiver::class.java.name -> HabitsWidget()
                MediaWidgetReceiver::class.java.name -> MediaWidget()
                else -> null
            }
        } ?: return finish()
        val manager = GlanceAppWidgetManager(this)
        val glanceId = manager.getGlanceIdBy(id)
        val settings = (application as YearbookApplication).graph.settings
        val mode = ThemeMode.entries.firstOrNull { it.name == settings["ui.theme"] } ?: ThemeMode.SYSTEM
        val palette = Palette.entries.firstOrNull { it.name == settings["ui.palette"] } ?: Palette.DYNAMIC
        lifecycleScope.launch {
            val saved = WidgetStyle.of(widget.getAppWidgetState<Preferences>(this@WidgetConfigActivity, glanceId))
            val size = manager.getAppWidgetSizes(glanceId).firstOrNull()?.takeIf { it.width > 0.dp && it.height > 0.dp } ?: DpSize(250.dp, 180.dp)
            setContent {
                YearbookTheme(mode, palette, dynamic = { WidgetColors.systemScheme(this@WidgetConfigActivity, it) }) {
                    Surface(Modifier.fillMaxSize()) { Editor(widget, size, saved) { save(widget, glanceId, id, it) } }
                }
            }
        }
    }

    private fun save(widget: GlanceAppWidget, glanceId: GlanceId, id: Int, style: WidgetStyle) {
        lifecycleScope.launch {
            updateAppWidgetState(this@WidgetConfigActivity, glanceId) { style.save(it) }
            widget.update(this@WidgetConfigActivity, glanceId)
            setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
            finish()
        }
    }

    @Composable
    private fun Editor(widget: GlanceAppWidget, size: DpSize, saved: WidgetStyle, onSave: (WidgetStyle) -> Unit) {
        var style by remember { mutableStateOf(saved) }
        var saving by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Вид виджета", style = MaterialTheme.typography.titleLarge)
            Preview(widget, size, style)
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Group("Цвета") {
                    Palette.entries.filter { it != Palette.DYNAMIC || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }.forEach { p ->
                        FilterChip(
                            style.palette == p, { style = style.copy(palette = p) }, label = { Text(p.title) },
                            leadingIcon = { if (p != Palette.DYNAMIC) Box(Modifier.size(14.dp).background(p.seed, CircleShape)) },
                        )
                    }
                }
                Group("Тема") {
                    listOf(ThemeMode.SYSTEM to "Как в системе", ThemeMode.LIGHT to "Светлая", ThemeMode.DARK to "Тёмная").forEach { (m, name) ->
                        FilterChip(style.mode == m, { style = style.copy(mode = m) }, label = { Text(name) })
                    }
                }
                Amount("Непрозрачность фона", "${style.opacity}%", style.opacity, 0..100, 5) { style = style.copy(opacity = it) }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Amount("Скругление углов", "${style.radius}", style.radius, 0..40, 4) { style = style.copy(radius = it) }
                Group("Размер текста") {
                    listOf(85 to "Мелкий", 100 to "Обычный", 120 to "Крупный", 140 to "Очень крупный").forEach { (v, name) ->
                        FilterChip(style.text == v, { style = style.copy(text = v) }, label = { Text(name) })
                    }
                }
                Amount("Строк, не больше", "${style.rows}", style.rows, 1..WidgetStyle.MAX_ROWS, 1) { style = style.copy(rows = it) }
                Toggle("Заголовок", style.title) { style = style.copy(title = it) }
                if (widget is SummaryWidget) Toggle("Итог за 7 дней", style.week) { style = style.copy(week = it) }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { style = WidgetStyle() }) { Text("Вернуть как было") }
                Box(Modifier.weight(1f))
                TextButton(onClick = { finish() }) { Text("Отмена") }
                Button(enabled = !saving, onClick = { saving = true; onSave(style) }) { Text("Готово") }
            }
        }
    }

    /** Под виджетом — пёстрая подложка вместо обоев: на ней видно, насколько фон прозрачный. */
    @OptIn(ExperimentalGlanceApi::class)
    @Composable
    private fun Preview(widget: GlanceAppWidget, size: DpSize, style: WidgetStyle) {
        var views by remember { mutableStateOf<RemoteViews?>(null) }
        LaunchedEffect(style) {
            views = withContext(Dispatchers.Default) {
                val state: Preferences = mutablePreferencesOf().also(style::save)
                widget.runComposition(this@WidgetConfigActivity, sizes = listOf(size), state = state).first()
            }
        }
        Box(
            Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(Color(0xFF355C7D), Color(0xFFC06C84), Color(0xFFF8B195))), RoundedCornerShape(20.dp)).padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                // Кнопки в превью не нажимаются: это настоящие кнопки, таймер бы запустился.
                factory = { object : FrameLayout(it) { override fun onInterceptTouchEvent(ev: MotionEvent?) = true } },
                modifier = Modifier.heightIn(max = 260.dp).size(size),
                update = { frame -> views?.let { v -> frame.removeAllViews(); frame.addView(v.apply(frame.context, frame)) } },
            )
        }
    }
}

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    Column {
        Text(title, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun Amount(title: String, value: String, current: Int, range: IntRange, step: Int, onChange: (Int) -> Unit) {
    Column {
        Row {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(value, style = MaterialTheme.typography.titleSmall)
        }
        Slider(
            current.toFloat(), { v -> onChange(Math.round(v)) },
            valueRange = range.first.toFloat()..range.last.toFloat(), steps = (range.last - range.first) / step - 1,
        )
    }
}

@Composable
private fun Toggle(title: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        Switch(on, onChange)
    }
}
