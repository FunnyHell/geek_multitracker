package app.yearbook.android

import android.content.ComponentName
import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.service.notification.NotificationListenerService
import app.yearbook.Settings as AppSettings
import app.yearbook.collector.youtube.PlaybackTracker
import app.yearbook.collector.youtube.YtSource
import java.util.concurrent.Executors

/**
 * Что играет в YouTube и YouTube Music: доступ к уведомлениям даёт право читать медиасессии других приложений
 * (так работают скробблеры). Сами уведомления не читаются. Пишем только время воспроизведения, без пауз.
 */
class MediaListener : NotificationListenerService() {
    private val io = Executors.newSingleThreadExecutor()
    private val controllers = mutableMapOf<String, MediaController>()
    private val callbacks = mutableMapOf<String, MediaController.Callback>()
    private var tracker: PlaybackTracker? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list -> attach(list.orEmpty()) }

    override fun onListenerConnected() {
        val app = application as YearbookApplication
        if (!app.graph.settings.flag(AppSettings.COLLECT_YOUTUBE, default = true)) return
        tracker = PlaybackTracker(app.graph.youtube, "ANDROID", app.graph.clock::nowMs)
        val msm = getSystemService(MediaSessionManager::class.java)
        val me = ComponentName(this, MediaListener::class.java)
        runCatching {
            msm.addOnActiveSessionsChangedListener(sessionsListener, me)
            attach(msm.getActiveSessions(me))
        }
    }

    override fun onListenerDisconnected() {
        runCatching { getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(sessionsListener) }
        controllers.forEach { (p, c) -> callbacks[p]?.let(c::unregisterCallback) }
        controllers.clear(); callbacks.clear()
        io.execute { tracker?.onStopped() }
    }

    private fun attach(list: List<MediaController>) {
        val relevant = list.filter { sourceOf(it.packageName) != null }.associateBy { it.packageName }
        (controllers.keys - relevant.keys).forEach { p -> callbacks.remove(p)?.let { controllers[p]?.unregisterCallback(it) }; controllers.remove(p) }
        relevant.forEach { (p, c) ->
            if (controllers[p]?.sessionToken == c.sessionToken) return@forEach
            callbacks.remove(p)?.let { controllers[p]?.unregisterCallback(it) }
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = update(c)
                override fun onMetadataChanged(metadata: MediaMetadata?) = update(c)
                override fun onSessionDestroyed() = update(null)
            }
            c.registerCallback(cb)
            controllers[p] = c; callbacks[p] = cb
            update(c)
        }
        if (relevant.isEmpty()) update(null)
    }

    private fun update(c: MediaController?) {
        val playing = c?.takeIf { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val meta = playing?.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        val album = meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)?.ifBlank { null }
        val length = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION)?.let { (it / 1000).toInt() }?.takeIf { it > 0 }
        val source = playing?.let { sourceOf(it.packageName) }
        io.execute {
            val t = tracker ?: return@execute
            if (source == null || title.isNullOrBlank()) t.onStopped()
            else t.onPlaying(source, title, artist?.removeSuffix(" - Topic"), album = album, trackSec = length)
        }
    }

    companion object {
        private fun sourceOf(pkg: String): YtSource? = when (pkg) {
            "com.google.android.apps.youtube.music" -> YtSource.YTM
            "com.google.android.youtube", "app.revanced.android.youtube", "app.rvx.android.youtube" -> YtSource.YT
            else -> null
        }

        fun enabled(context: Context): Boolean =
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                .contains(ComponentName(context, MediaListener::class.java).flattenToString())
    }
}
