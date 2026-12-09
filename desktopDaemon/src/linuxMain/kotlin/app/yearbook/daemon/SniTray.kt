package app.yearbook.daemon

import app.yearbook.daemon.dbus.DBusBusType
import app.yearbook.daemon.dbus.DBusConnection
import app.yearbook.daemon.dbus.DBusError
import app.yearbook.daemon.dbus.DBusHandlerResult
import app.yearbook.daemon.dbus.DBusMessage
import app.yearbook.daemon.dbus.DBusMessageIter
import app.yearbook.daemon.dbus.DBusObjectPathVTable
import app.yearbook.daemon.dbus.dbus_bus_get
import app.yearbook.daemon.dbus.dbus_bus_request_name
import app.yearbook.daemon.dbus.dbus_connection_flush
import app.yearbook.daemon.dbus.dbus_connection_read_write_dispatch
import app.yearbook.daemon.dbus.dbus_connection_send
import app.yearbook.daemon.dbus.dbus_connection_try_register_object_path
import app.yearbook.daemon.dbus.dbus_error_free
import app.yearbook.daemon.dbus.dbus_error_init
import app.yearbook.daemon.dbus.dbus_message_get_args
import app.yearbook.daemon.dbus.dbus_message_get_interface
import app.yearbook.daemon.dbus.dbus_message_get_member
import app.yearbook.daemon.dbus.dbus_message_iter_append_basic
import app.yearbook.daemon.dbus.dbus_message_iter_close_container
import app.yearbook.daemon.dbus.dbus_message_iter_init_append
import app.yearbook.daemon.dbus.dbus_message_iter_open_container
import app.yearbook.daemon.dbus.dbus_message_new_method_call
import app.yearbook.daemon.dbus.dbus_message_new_method_return
import app.yearbook.daemon.dbus.dbus_message_new_signal
import app.yearbook.daemon.dbus.dbus_message_unref
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.COpaquePointer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.MemScope
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.staticCFunction
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.posix.getpid
import platform.posix.sleep

/**
 * Значок в трее Linux по протоколу StatusNotifierItem (KDE, XFCE, Cinnamon, Budgie, waybar;
 * в GNOME — с расширением AppIndicator). Левый клик — открыть окно, средний — пауза отслеживания.
 * Контекстное меню через com.canonical.dbusmenu не реализовано: остальные действия доступны в окне.
 */
internal object SniTray {
    // Коды типов D-Bus (в заголовках — макросы с приведением, cinterop их не экспортирует).
    private const val T_INVALID = 0
    private const val T_STRING = 's'.code
    private const val T_BOOLEAN = 'b'.code
    private const val T_OBJECT_PATH = 'o'.code
    private const val T_VARIANT = 'v'.code
    private const val T_ARRAY = 'a'.code
    private const val T_DICT_ENTRY = 'e'.code
    private const val NAME_FLAG_DO_NOT_QUEUE = 4u

    private const val PATH = "/StatusNotifierItem"
    private const val IFACE = "org.kde.StatusNotifierItem"

    private var conn: CPointer<DBusConnection>? = null
    @kotlin.concurrent.Volatile private var running = true
    @kotlin.concurrent.Volatile private var dirty = false
    var state: () -> TrayState = { TrayState("Yearbook", false, 0) }
    var onAction: (TrayAction) -> Unit = {}
    private val busName by lazy { "org.kde.StatusNotifierItem-${getpid()}-1" }

    fun run(state: () -> TrayState, onAction: (TrayAction) -> Unit) = memScoped {
        this@SniTray.state = state
        this@SniTray.onAction = onAction
        val err = alloc<DBusError>()
        dbus_error_init(err.ptr)
        val c = dbus_bus_get(DBusBusType.DBUS_BUS_SESSION, err.ptr)
        if (c == null) {
            dbus_error_free(err.ptr)
            // Нет сессионной шины (headless): демон работает без значка.
            while (running) sleep(1u)
            return@memScoped
        }
        conn = c
        dbus_bus_request_name(c, busName, NAME_FLAG_DO_NOT_QUEUE, err.ptr)
        val vtable = alloc<DBusObjectPathVTable>()
        vtable.message_function = staticCFunction(::sniHandle)
        dbus_connection_try_register_object_path(c, PATH, vtable.ptr, null, err.ptr)
        dbus_error_free(err.ptr)

        var ticks = 0
        while (running) {
            // Регистрация в StatusNotifierWatcher повторяется раз в минуту: если панель перезапустилась,
            // значок вернётся сам. Повторная регистрация того же имени безопасна.
            if (ticks % 240 == 0) register(c)
            if (dirty) { dirty = false; emit(c, "NewIcon"); emit(c, "NewTitle"); emit(c, "NewToolTip"); emit(c, "NewStatus") }
            dbus_connection_read_write_dispatch(c, 250)
            ticks++
        }
    }

    fun refresh() { dirty = true }
    fun stop() { running = false }

    private fun register(c: CPointer<DBusConnection>) = memScoped {
        val msg = dbus_message_new_method_call(
            "org.kde.StatusNotifierWatcher", "/StatusNotifierWatcher", "org.kde.StatusNotifierWatcher", "RegisterStatusNotifierItem",
        ) ?: return@memScoped
        val iter = alloc<DBusMessageIter>()
        dbus_message_iter_init_append(msg, iter.ptr)
        appendString(iter.ptr, busName)
        dbus_connection_send(c, msg, null)
        dbus_connection_flush(c)
        dbus_message_unref(msg)
    }

    private fun emit(c: CPointer<DBusConnection>, signal: String) {
        val msg = dbus_message_new_signal(PATH, IFACE, signal) ?: return
        dbus_connection_send(c, msg, null)
        dbus_message_unref(msg)
    }

    private fun MemScope.appendString(iter: CPointer<DBusMessageIter>, value: String, type: Int = T_STRING) {
        val p = alloc<CPointerVar<ByteVar>>()
        p.value = value.cstr.ptr
        dbus_message_iter_append_basic(iter, type, p.ptr)
    }

    private fun MemScope.appendVariant(iter: CPointer<DBusMessageIter>, value: Any) {
        val sub = alloc<DBusMessageIter>()
        val sig = when (value) { is Boolean -> "b"; is ObjectPath -> "o"; else -> "s" }
        dbus_message_iter_open_container(iter, T_VARIANT, sig, sub.ptr)
        when (value) {
            is Boolean -> { val b = alloc<IntVar>(); b.value = if (value) 1 else 0; dbus_message_iter_append_basic(sub.ptr, T_BOOLEAN, b.ptr) }
            is ObjectPath -> appendString(sub.ptr, value.path, T_OBJECT_PATH)
            else -> appendString(sub.ptr, value.toString())
        }
        dbus_message_iter_close_container(iter, sub.ptr)
    }

    private class ObjectPath(val path: String)

    private fun properties(): Map<String, Any> {
        val s = state()
        return linkedMapOf(
            "Category" to "ApplicationStatus",
            "Id" to "yearbook",
            "Title" to s.tooltip,
            "Status" to "Active",
            "IconName" to if (s.paused) "media-playback-pause" else if (s.runningTimers > 0) "media-record" else "office-calendar",
            "ItemIsMenu" to false,
            "Menu" to ObjectPath("/NO_DBUSMENU"),
        )
    }

    fun handle(c: CPointer<DBusConnection>?, msg: CPointer<DBusMessage>?): DBusHandlerResult = memScoped {
        if (c == null || msg == null) return@memScoped DBusHandlerResult.DBUS_HANDLER_RESULT_NOT_YET_HANDLED
        val iface = dbus_message_get_interface(msg)?.toKString()
        val member = dbus_message_get_member(msg)?.toKString()
        val reply = dbus_message_new_method_return(msg) ?: return@memScoped DBusHandlerResult.DBUS_HANDLER_RESULT_NEED_MEMORY
        val iter = alloc<DBusMessageIter>()
        dbus_message_iter_init_append(reply, iter.ptr)
        when {
            iface == IFACE && (member == "Activate" || member == "ContextMenu") -> onAction(TrayAction.OPEN)
            iface == IFACE && member == "SecondaryActivate" -> onAction(TrayAction.PAUSE_TOGGLE)
            iface == IFACE && member == "Scroll" -> Unit
            iface == "org.freedesktop.DBus.Properties" && member == "Get" -> {
                val err = alloc<DBusError>(); dbus_error_init(err.ptr)
                val a = alloc<CPointerVar<ByteVar>>()
                val b = alloc<CPointerVar<ByteVar>>()
                dbus_message_get_args(msg, err.ptr, T_STRING, a.ptr, T_STRING, b.ptr, T_INVALID)
                dbus_error_free(err.ptr)
                val value = properties()[b.value?.toKString()]
                if (value == null) { dbus_message_unref(reply); return@memScoped DBusHandlerResult.DBUS_HANDLER_RESULT_NOT_YET_HANDLED }
                appendVariant(iter.ptr, value)
            }
            iface == "org.freedesktop.DBus.Properties" && member == "GetAll" -> {
                val dict = alloc<DBusMessageIter>()
                dbus_message_iter_open_container(iter.ptr, T_ARRAY, "{sv}", dict.ptr)
                for ((k, v) in properties()) {
                    val entry = alloc<DBusMessageIter>()
                    dbus_message_iter_open_container(dict.ptr, T_DICT_ENTRY, null, entry.ptr)
                    appendString(entry.ptr, k)
                    appendVariant(entry.ptr, v)
                    dbus_message_iter_close_container(dict.ptr, entry.ptr)
                }
                dbus_message_iter_close_container(iter.ptr, dict.ptr)
            }
            else -> { dbus_message_unref(reply); return@memScoped DBusHandlerResult.DBUS_HANDLER_RESULT_NOT_YET_HANDLED }
        }
        dbus_connection_send(c, reply, null)
        dbus_message_unref(reply)
        DBusHandlerResult.DBUS_HANDLER_RESULT_HANDLED
    }
}

/** Обработчик сообщений D-Bus: C-колбэк должен быть функцией верхнего уровня без замыканий. */
@Suppress("UNUSED_PARAMETER")
private fun sniHandle(c: CPointer<DBusConnection>?, msg: CPointer<DBusMessage>?, data: COpaquePointer?): DBusHandlerResult =
    SniTray.handle(c, msg)
