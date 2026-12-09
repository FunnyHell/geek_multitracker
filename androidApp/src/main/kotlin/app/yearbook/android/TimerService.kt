package app.yearbook.android

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import app.yearbook.habits.RunningTimer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Уведомление идущего таймера в шторке. Отсчёт хранится в БД (строка сессии без ended_at),
 * сервис лишь отображает его системным хронометром и даёт кнопку «Стоп» — поэтому убийство
 * процесса или перезагрузка ничего не теряют: при следующем запуске уведомление восстановится.
 */
class TimerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val app get() = application as YearbookApplication

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        when (intent?.action) {
            ACTION_STOP -> {
                val sessionId = intent.getStringExtra(EXTRA_SESSION) ?: return START_NOT_STICKY
                scope.launch {
                    app.graph.habits.stop(sessionId)
                    refresh()
                }
            }
            else -> scope.launch { refresh() }
        }
        return START_NOT_STICKY
    }

    private fun refresh() {
        val running = app.graph.habits.runningTimers()
        if (running.isEmpty()) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        startForeground(NOTIFICATION_ID, build(running), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    private fun build(running: List<RunningTimer>): Notification {
        val first = running.first()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, first.sessionId.hashCode(),
            Intent(this, TimerService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_SESSION, first.sessionId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val title = if (running.size == 1) first.habitName else "${first.habitName} и ещё ${running.size - 1}"
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText("Таймер идёт")
            .setUsesChronometer(true)
            .setWhen(first.startedAt)
            .setShowWhen(true)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Стоп", stop).build())
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "timer"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "app.yearbook.STOP_TIMER"
        private const val EXTRA_SESSION = "session"

        fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, "Таймер привычек", NotificationManager.IMPORTANCE_LOW))
            }
        }

        /** Синхронизировать уведомление с текущими таймерами (вызывается UI при изменении БД). */
        fun sync(context: Context, running: List<RunningTimer>) {
            val intent = Intent(context, TimerService::class.java)
            if (running.isNotEmpty()) context.startForegroundService(intent)
            else context.stopService(intent)
        }
    }
}
