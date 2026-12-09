package app.yearbook.android

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import app.yearbook.AppGraph
import app.yearbook.Settings

/**
 * Новые приложения на телефоне. Android 8+ не доставляет PACKAGE_ADDED приложениям в фоне,
 * поэтому список сверяется при ежечасном сборе: уведомление ведёт в Yearbook, где плашка предложит
 * отметить приложение как игру, читалку или привычку. Те же ключи, что у демона на ПК.
 */
object NewAppsNotifier {
    private const val CHANNEL = "new_apps"
    private const val NOTIFICATION_ID = 11

    /** Подписи приложений с иконкой в лаунчере — так же, как их показывает экран «Приложения». */
    fun launcherApps(context: Context): List<Pair<String, ApplicationInfo>> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        return pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != context.packageName }
            .map { pm.getApplicationLabel(it).toString() to it }
    }

    fun check(context: Context, graph: AppGraph) {
        val labels = launcherApps(context).map { app.yearbook.apps.AppNames.key(it.first) }
        if (labels.isEmpty()) return
        val known = graph.settings[Settings.KNOWN_APPS]
        val notified = graph.settings[Settings.NOTIFIED_APPS]
        if (known == null && notified == null) { graph.settings[Settings.NOTIFIED_APPS] = labels.joinToString("\n"); return }
        val seen = (known.orEmpty().lines() + notified.orEmpty().lines()).toSet()
        val fresh = launcherApps(context).filter { app.yearbook.apps.AppNames.key(it.first) !in seen }
        if (fresh.isEmpty()) return
        graph.settings[Settings.NOTIFIED_APPS] = (notified.orEmpty().lines() + fresh.map { app.yearbook.apps.AppNames.key(it.first) }).filter { it.isNotBlank() }.joinToString("\n")
        if (!graph.settings.flag(Settings.NOTIFY_NEW_APPS, default = true)) return
        if (context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return

        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Новые приложения", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val names = fresh.map { it.first }
        val game = fresh.any { it.second.category == ApplicationInfo.CATEGORY_GAME }
        val text = if (names.size == 1) "${names[0]} — ${if (game) "отслеживать время в игре?" else "отслеживать время?"}"
        else "${names.take(3).joinToString(", ")}${if (names.size > 3) " и ещё ${names.size - 3}" else ""} — отметить в Yearbook?"
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = android.app.Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(if (names.size == 1) "Новое приложение" else "Новые приложения")
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIFICATION_ID, n)
    }
}
