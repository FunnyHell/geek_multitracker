package app.yearbook.ui

import app.yearbook.AppGraph
import app.yearbook.update.AppRelease
import app.yearbook.update.AppUpdates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** @property progress доля скачанного; null — сейчас ничего не ставится. */
data class UpdateState(
    val release: AppRelease? = null,
    val checking: Boolean = false,
    val progress: Float? = null,
    val message: String? = null,
)

/** Обновление приложения для интерфейса: проверка, скачивание, установка. */
class UpdateModel(private val graph: AppGraph, private val platform: Platform, private val scope: CoroutineScope) {
    val state = MutableStateFlow(UpdateState())
    val updates: AppUpdates get() = graph.updates

    /** Пока приложение открыто, раз в час смотрит, не пора ли проверить (сеть — не чаще раза в 6 часов). */
    fun watch() {
        if (updates.current == null) return
        scope.launch(Dispatchers.Default) {
            while (true) {
                val found = updates.checkIfStale()
                state.update { it.copy(release = found) }
                delay(3_600_000)
            }
        }
    }

    fun check() {
        if (state.value.checking) return
        state.update { it.copy(checking = true, message = null) }
        scope.launch {
            val r = runCatching { withContext(Dispatchers.Default) { updates.check() } }
            state.update {
                it.copy(
                    checking = false, release = r.getOrNull() ?: it.release,
                    message = r.fold({ v -> if (v == null) "Установлена последняя версия" else null }, { e -> "Не удалось проверить: ${e.message}" }),
                )
            }
        }
    }

    /** Поставить из приложения; если платформа не умеет — открыть файл или страницу релиза в браузере. */
    fun install() {
        val release = state.value.release ?: return
        if (state.value.progress != null) return
        if (!platform.canInstall(release)) { platform.openUrl(release.asset("-android.apk")?.url?.takeIf { !platform.isDesktop } ?: release.pageUrl); return }
        state.update { it.copy(progress = 0f, message = null) }
        scope.launch {
            try {
                withContext(Dispatchers.Default) { platform.installUpdate(release) { p -> state.update { it.copy(progress = p) } } }
                // Дальше приложение закрывается само; progress остаётся, чтобы кнопку не нажали второй раз.
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state.update { it.copy(progress = null, message = "Ошибка: ${e.message ?: e::class.simpleName}") }
            }
        }
    }
}
