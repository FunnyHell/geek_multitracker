package app.yearbook.daemon

import app.yearbook.collector.youtube.MediaSession
import app.yearbook.daemon.mpris.YbPlayer
import app.yearbook.daemon.mpris.yb_players
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.get
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString

/** Плееры MPRIS из сеансовой шины D-Bus. null — шины нет. */
internal fun linuxMediaSessions(): List<MediaSession>? = memScoped {
    val buf = allocArray<YbPlayer>(MAX_PLAYERS)
    val n = yb_players(buf, MAX_PLAYERS)
    if (n < 0) return null
    (0 until n).map { i ->
        val p = buf[i]
        MediaSession(
            app = p.app.toKString(), title = p.title.toKString(), artist = p.artist.toKString().ifBlank { null }, album = p.album.toKString().ifBlank { null },
            lengthSec = (p.lengthUs / 1_000_000).toInt().takeIf { it > 0 }, playing = p.playing != 0, url = p.url.toKString().ifBlank { null },
        )
    }
}

private const val MAX_PLAYERS = 16
