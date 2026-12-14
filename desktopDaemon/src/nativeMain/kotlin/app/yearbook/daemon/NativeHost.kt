package app.yearbook.daemon

import app.yearbook.auth.CredentialVault
import app.yearbook.collector.process.ProcessProbe

/** Действия пункта меню трея. */
enum class TrayAction { OPEN, SYNC, PAUSE_TOGGLE, STOP_TIMERS, QUIT }

data class TrayState(val tooltip: String, val paused: Boolean, val runningTimers: Int)

/** Всё, что зависит от ОС. Реализации: Win32 (mingwMain) и Linux (linuxMain). */
interface NativeHost {
    val dataDir: String
    val processProbe: ProcessProbe
    fun vault(): CredentialVault
    fun openUrl(url: String)
    /** Запуск UI-процесса (Compose Desktop) рядом с демоном. */
    fun launchUi()
    fun setAutostart(enabled: Boolean)
    /** Системное уведомление от значка в трее; щелчок по нему открывает окно. */
    fun notify(title: String, text: String)
    /** Названия установленных программ (Windows: ключи Uninstall реестра); пусто — платформа не умеет. */
    fun installedAppNames(): List<String> = emptyList()
    /** Что играет в других программах по данным системы; null — платформа не умеет, остаются заголовки окон. */
    fun mediaSessions(): List<app.yearbook.collector.youtube.MediaSession>? = null
    fun localIpv4(): String?
    fun deviceName(): String
    fun osName(): String

    /** Цикл значка в трее на текущем (главном) потоке; возвращается после [stopTray]. */
    fun runTray(state: () -> TrayState, onAction: (TrayAction) -> Unit)
    fun updateTray()
    fun stopTray()

    /** Проверка, жив ли процесс с таким PID (для устаревшего lock-файла). */
    fun isProcessAlive(pid: Long): Boolean
    fun currentPid(): Long
    fun readFile(path: String): String?
    fun writeFile(path: String, text: String, private: Boolean = false)
    fun deleteFile(path: String)
}

expect fun createNativeHost(): NativeHost
