package app.yearbook.youtube

import app.yearbook.collector.youtube.BrowserTitles
import app.yearbook.collector.youtube.Takeout
import app.yearbook.collector.youtube.YtSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YouTubeParseTest {
    @Test
    fun takeout() {
        val json = """[
          {"header":"YouTube","title":"Watched Some Video","titleUrl":"https://www.youtube.com/watch?v=abc123","subtitles":[{"name":"Chan"}],"time":"2024-01-31T12:34:56.789Z","products":["YouTube"]},
          {"header":"YouTube Music","title":"Вы посмотрели Song","titleUrl":"https://music.youtube.com/watch?v=xyz&list=1","subtitles":[{"name":"Artist - Topic"}],"time":"2024-02-01T00:00:00Z","products":["YouTube"]},
          {"header":"YouTube","title":"Watched removed video","time":"2024-02-01T00:00:00Z","products":["YouTube"]}
        ]"""
        val e = Takeout.parse(json)
        assertEquals(2, e.size)
        assertEquals("Some Video", e[0].title)
        assertEquals("abc123", e[0].videoId)
        assertEquals(1706704496789L, e[0].at)
        assertEquals(YtSource.YTM, e[1].source)
        assertEquals("Artist", e[1].channel)
        assertEquals("xyz", e[1].videoId)
    }

    @Test
    fun titles() {
        assertEquals(YtSource.YT to "Cool video", BrowserTitles.parse("(3) Cool video - YouTube - Google Chrome"))
        assertEquals(YtSource.YTM to "Song", BrowserTitles.parse("Song - YouTube Music"))
        assertNull(BrowserTitles.parse("YouTube - Google Chrome"))
        assertEquals(true, BrowserTitles.isBrowser("msedge.exe"))
        assertEquals(YtSource.YTM to "AIZO", BrowserTitles.parse("AIZO | YouTube Music - Zen Browser"))
        assertEquals(true, BrowserTitles.isBrowser("zen.exe"))
        assertEquals(YtSource.YT to "A - B", BrowserTitles.parse("A - B - YouTube — Mozilla Firefox"))
        assertNull(BrowserTitles.parse("YouTube Music - Zen Browser"))
        assertNull(BrowserTitles.parse("Inbox - Gmail - Zen Browser"))
    }
}
