package app.yearbook.ui.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import app.yearbook.ui.AppViewModel
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import java.awt.Cursor
import java.awt.MouseInfo
import java.awt.Robot
import java.io.File
import java.net.URI
import javax.swing.Timer
import kotlin.math.abs
import kotlin.math.sign

/**
 * Заголовок окна в цвет фона и без светлой рамки (Windows 11, DWM). Кнопки, привязка к краям и
 * изменение размера остаются системными — в отличие от полностью своего заголовка.
 */
object WindowChrome {
    @Suppress("FunctionName")
    private interface Dwm : Library {
        fun DwmSetWindowAttribute(hwnd: Pointer, attribute: Int, value: IntByReference, size: Int): Int
    }

    private val windows = System.getProperty("os.name").lowercase().contains("win")
    private val dwm: Dwm? by lazy { if (windows) runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull() else null }

    private const val DARK_MODE = 20
    private const val BORDER_COLOR = 34
    private const val CAPTION_COLOR = 35
    private const val TEXT_COLOR = 36
    private const val COLOR_NONE = 0xFFFFFFFE.toInt()

    /** ARGB → COLORREF (0x00BBGGRR). */
    private fun colorRef(argb: Int) = ((argb and 0xFF) shl 16) or (argb and 0xFF00) or ((argb shr 16) and 0xFF)

    fun apply(window: ComposeWindow, background: Int, text: Int, dark: Boolean) {
        val api = dwm ?: return
        runCatching {
            val hwnd = Pointer(window.windowHandle)
            fun set(attr: Int, v: Int) = api.DwmSetWindowAttribute(hwnd, attr, IntByReference(v), 4)
            set(DARK_MODE, if (dark) 1 else 0)
            set(CAPTION_COLOR, colorRef(background))
            set(TEXT_COLOR, colorRef(text))
            set(BORDER_COLOR, COLOR_NONE)
        }
    }
}

/**
 * Средняя кнопка мыши — автопрокрутка как в браузере: нажали и ведёте мышь вверх/вниз, скорость растёт с
 * расстоянием. Если кнопку отпустить сразу, режим держится до следующего щелчка. Прокрутку делают обычные
 * события колеса (Robot) — она срабатывает у того списка, над которым курсор.
 */
class AutoScroll(private val window: ComposeWindow) {
    private val robot = runCatching { Robot() }.getOrNull()
    private var anchorY = 0
    private var pressedAt = 0L
    private var acc = 0.0
    private var timer: Timer? = null
    val active: Boolean get() = timer != null

    fun press() {
        if (active) { stop(); return }
        val r = robot ?: return
        anchorY = MouseInfo.getPointerInfo()?.location?.y ?: return
        pressedAt = System.currentTimeMillis()
        acc = 0.0
        window.cursor = Cursor.getPredefinedCursor(Cursor.N_RESIZE_CURSOR)
        timer = Timer(16) {
            val y = MouseInfo.getPointerInfo()?.location?.y ?: return@Timer
            val d = y - anchorY
            if (abs(d) > 10) {
                acc += sign(d.toDouble()) * (abs(d) - 10) / 400.0 // ~2,5 щелчка колеса в секунду на каждые 10 px
                val n = acc.toInt()
                if (n != 0) { r.mouseWheel(n); acc -= n }
            }
        }.apply { start() }
    }

    /** Отпустили среднюю кнопку: если держали дольше 300 мс — это был режим «удерживать», выключаем. */
    fun release() { if (active && System.currentTimeMillis() - pressedAt > 300) stop() }

    fun stop() {
        timer?.stop(); timer = null
        window.cursor = Cursor.getDefaultCursor()
    }
}

/** Корень окна: боковые кнопки мыши (назад/вперёд по страницам), автопрокрутка и перетаскивание файлов. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun WindowInput(vm: AppViewModel, window: ComposeWindow, content: @Composable BoxScope.() -> Unit) {
    val scroll = remember(window) { AutoScroll(window) }
    DisposableEffect(scroll) { onDispose { scroll.stop() } }
    val drop = remember {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty()
                    .mapNotNull { runCatching { File(URI(it)) }.getOrNull() }
                    .filter { it.isFile && it.extension.lowercase() in listOf("json", "zip") }
                files.forEach { f -> vm.importDropped(f.name) { f.inputStream().use { app.yearbook.ui.ExportFiles.read(f.name, it) } } }
                return files.isNotEmpty()
            }
        }
    }
    Box(
        Modifier.fillMaxSize()
            .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { e ->
                when {
                    e.buttons.isBackPressed -> vm.nav.back()
                    e.buttons.isForwardPressed -> vm.nav.forward()
                    e.buttons.isTertiaryPressed -> scroll.press()
                    scroll.active -> scroll.stop()
                }
            }
            .onPointerEvent(PointerEventType.Release, PointerEventPass.Initial) { e ->
                if (!e.buttons.isTertiaryPressed) scroll.release()
            }
            .dragAndDropTarget(shouldStartDragAndDrop = { true }, target = drop),
        content = content,
    )
}
