package app.yearbook.youtube

import app.yearbook.collector.youtube.BrowserPlayback
import app.yearbook.collector.youtube.Heard
import app.yearbook.collector.youtube.MatchResult
import app.yearbook.collector.youtube.MediaSession
import app.yearbook.collector.youtube.NowPlaying
import app.yearbook.collector.youtube.Reading
import app.yearbook.collector.youtube.TitleReader
import app.yearbook.collector.youtube.TrackCandidate
import app.yearbook.collector.youtube.TrackMatcher
import app.yearbook.collector.youtube.YtSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TrackMatchingTest {
    private fun c(title: String, artist: String, sec: Int, rank: Long = 100_000, id: String? = null) =
        TrackCandidate(title, listOf(artist), sec, trackId = id, deezerId = (title + artist + sec).hashCode().toLong(), rank = rank)

    private fun found(h: Heard, vararg list: TrackCandidate, known: Set<String> = emptySet()) =
        (TrackMatcher.match(h, list.toList(), known) as? MatchResult.Found)?.track?.let { it.artists.first() to it.title }

    @Test
    fun readsTitles() {
        assertEquals("MONTERO (Call Me By Your Name)", TitleReader.clean("MONTERO (Call Me By Your Name) (Official Video)"))
        assertEquals("ファイトソング (Fight Song) - Eve", TitleReader.clean("ファイトソング (Fight Song) - Eve Music Video"))
        assertEquals("Song", TitleReader.clean("Song (Remastered 2011)"))
        assertEquals("Song", TitleReader.clean("Song - 2009 Remaster"))
        assertEquals("Song (Live)", TitleReader.clean("Song (Live)"))
        assertTrue(Reading("Frontiers", "Awich") in TitleReader.read("Awich - Frontiers (Prod. Chaki Zulu) / アーウィッチ", null))
        assertTrue(Reading("いらない", null) in TitleReader.read("いらない - IRANAI", null))
        assertTrue(Reading("ファイトソング", "Eve") in TitleReader.read("ファイトソング (Fight Song) - Eve Music Video", null))
        assertEquals("work", TitleReader.key("Ｗｏｒｋ"))
        assertEquals("Radio", TitleReader.clean("Radio"))
    }

    @Test
    fun artistDecides() {
        val h = Heard("Boss Bitch", "Doja Cat", trackSec = 134)
        assertEquals("Doja Cat" to "Boss Bitch", found(h, c("Boss Bitch", "Someone", 134, 900_000), c("Boss Bitch", "Doja Cat", 134), c("Boss Bitch (Karaoke)", "Doja Cat", 134, 999_999)))
        // Артист известен, а в каталоге только тёзка: не угадываем.
        assertEquals(MatchResult.Unsure, TrackMatcher.match(h, listOf(c("Boss Bitch", "Someone", 134, 900_000))))
        // Свой трек важнее такого же из каталога.
        val own = TrackMatcher.match(h, listOf(c("Boss Bitch", "Doja Cat", 134, 900_000), c("Boss Bitch", "Doja Cat", 134, 1, "t1"))) as MatchResult.Found
        assertEquals("t1", own.track.trackId)
    }

    @Test
    fun titleAloneNeedsLengthAndEvidence() {
        val mine = c("Radio", "Bershy", 190, 1, "t1")
        val rammstein = c("Radio", "Rammstein", 277, 684_821)
        // Слушали 290 с — своя «Radio» на 190 с не подходит, хотя название совпало.
        assertEquals("Rammstein" to "Radio", found(Heard("Radio", listenedSec = listOf(290)), mine, rammstein))
        assertNull(found(Heard("Radio", listenedSec = listOf(60)), mine, rammstein))
        // Одинаково известные тёзки — решает пользователь, если одного из них не слушали раньше.
        val a = c("Little Dreamer", "DeathbyRomy", 181, 309_480); val b = c("Little Dreamer", "Future Islands", 178, 298_998)
        assertNull(found(Heard("LITTLE DREAMER", listenedSec = listOf(180)), a, b))
        assertEquals("Future Islands", found(Heard("LITTLE DREAMER", listenedSec = listOf(180)), a, b, known = setOf("futureislands"))?.first)
        // Караоке и каверы не подставляются вместо песни.
        assertEquals(MatchResult.None, TrackMatcher.match(Heard("ビビデバ", listenedSec = listOf(170)), listOf(c("ビビデバ(カラオケ)", "POPS HIT MANIA", 165, 900_000))))
    }

    @Test
    fun remixIsAnotherSong() {
        val h = Heard("Song (Remix)", "Band", trackSec = 200)
        assertEquals("Band" to "Song (Remix)", found(h, c("Song", "Band", 200, 900_000), c("Song (Remix)", "Band", 200)))
        assertNull(found(h, c("Song", "Band", 200)))
        assertNull(found(Heard("Song", "Band"), c("Song (Live)", "Band", 200)))
        assertEquals("Band" to "Alive", found(Heard("Alive", "Band"), c("Alive", "Band", 200)))
    }

    private fun s(title: String, artist: String?, playing: Boolean = true, app: String = "zen", url: String? = null) = MediaSession(app, title, artist, null, 134, playing, url)

    @Test
    fun browserPlaybackJoinsTabAndPlayer() {
        val p = BrowserPlayback()
        val boss = NowPlaying(YtSource.YTM, "Boss Bitch", "Doja Cat", null, 134)
        assertNull(p.resolve(listOf("Новости - Zen Browser"), true, listOf(s("Boss Bitch", "Doja Cat")))) // ещё не знаем, что это YouTube Music
        assertEquals(boss, p.resolve(listOf("Boss Bitch | YouTube Music - Zen Browser"), true, listOf(s("Boss Bitch", "Doja Cat"), s("x", "y", app = "Spotify.exe"))))
        // Вкладка ушла в фон, трек сменился.
        assertEquals("Say So", p.resolve(listOf("Новости - Zen Browser"), true, listOf(s("Say So", "Doja Cat")))?.title)
        assertNull(p.resolve(listOf("Новости - Zen Browser"), true, listOf(s("Say So", "Doja Cat", playing = false))))
        assertNull(p.resolve(listOf("Boss Bitch | YouTube Music - Zen Browser"), true, listOf(s("Boss Bitch", "Doja Cat", playing = false))))
        // Тот же браузер включил другой сайт.
        assertNull(p.resolve(listOf("Home / X - Zen Browser"), true, listOf(s("Home / X", null))))
        assertNull(p.resolve(listOf("Новости - Zen Browser"), true, listOf(s("Say So", "Doja Cat"))))
        // Система о плеерах не сообщает — остаётся заголовок окна.
        assertEquals(NowPlaying(YtSource.YTM, "AIZO", null, null, null), BrowserPlayback().resolve(listOf("AIZO | YouTube Music - Zen Browser"), false, null))
        // Linux: адрес страницы известен сразу.
        assertEquals(boss, BrowserPlayback().resolve(emptyList(), false, listOf(s("Boss Bitch", "Doja Cat", url = "https://music.youtube.com/watch?v=1"))))
    }
}
