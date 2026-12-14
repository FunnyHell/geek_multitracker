package app.yearbook.daemon

import app.yearbook.collector.youtube.MediaSession
import app.yearbook.daemon.smtc.YbMedia
import app.yearbook.daemon.smtc.yb_media_sessions
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString

/** Плееры, о которых знает Windows (те же, что на панели громкости). null — узнать не удалось. */
internal fun windowsMediaSessions(): List<MediaSession>? = memScoped {
    val buf = allocArray<YbMedia>(MAX_SESSIONS)
    val n = yb_media_sessions(buf, MAX_SESSIONS)
    if (n < 0) return null
    (0 until n).map { i ->
        val m = buf[i]
        MediaSession(
            app = m.app.toKString(), title = m.title.toKString(), artist = m.artist.toKString().ifBlank { null }, album = m.album.toKString().ifBlank { null },
            lengthSec = (m.lengthMs / 1000).toInt().takeIf { it > 0 }, playing = m.status == PLAYING,
        )
    }
}

private const val MAX_SESSIONS = 16
private const val PLAYING = 4
