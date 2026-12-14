package app.yearbook.core

import app.yearbook.analytics.Interval
import app.yearbook.analytics.Intervals
import app.yearbook.analytics.StateInterval
import app.yearbook.analytics.TimeSplit
import app.yearbook.analytics.TimeState
import app.yearbook.domain.ActivityCategory.ANIME
import app.yearbook.domain.ActivityCategory.APPS
import app.yearbook.domain.ActivityCategory.GAMES
import app.yearbook.domain.ActivityCategory.MUSIC
import app.yearbook.domain.ActivityCategory.STUDY
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TimeSplitTest {

    @Test
    fun musicDuringGameIsSeparateFromGameAloneAndMusicAlone() {
        val split = TimeSplit.split(mapOf(GAMES to listOf(Interval(0, 100)), MUSIC to listOf(Interval(60, 80), Interval(90, 150))))
        assertEquals(
            listOf(
                StateInterval(TimeState(GAMES), Interval(0, 60)),
                StateInterval(TimeState(GAMES, true), Interval(60, 80)),
                StateInterval(TimeState(GAMES), Interval(80, 90)),
                StateInterval(TimeState(GAMES, true), Interval(90, 100)),
                StateInterval(TimeState(MUSIC), Interval(100, 150)),
            ),
            split,
        )
        assertEquals(mapOf(TimeState(GAMES) to 70L, TimeState(GAMES, true) to 30L, TimeState(MUSIC) to 50L), TimeSplit.totals(split))
    }

    @Test
    fun musicUnderOtherActivitiesIsNotSeparated() {
        val split = TimeSplit.split(mapOf(ANIME to listOf(Interval(0, 100)), MUSIC to listOf(Interval(50, 150))))
        assertEquals(mapOf(TimeState(ANIME) to 100L, TimeState(MUSIC) to 50L), TimeSplit.totals(split))
    }

    @Test
    fun sumOfStatesIsRealTime() {
        val random = kotlin.random.Random(7)
        repeat(50) {
            val lanes = listOf(GAMES, MUSIC, ANIME, STUDY, APPS).associateWith {
                List(random.nextInt(0, 20)) { val s = random.nextLong(0, 1000); Interval(s, s + random.nextLong(0, 80)) }
            }
            val split = TimeSplit.split(lanes)
            assertEquals(Intervals.total(lanes.values.flatten()), split.sumOf { it.interval.length })
            assertTrue(split.zipWithNext().all { (a, b) -> a.interval.end <= b.interval.start })
            assertTrue(split.none { it.state.withMusic && it.state.main != GAMES }, "музыка выделяется только у игр")
            assertEquals(Intervals.total(lanes.getValue(GAMES)), split.filter { it.state.main == GAMES }.sumOf { it.interval.length })
        }
    }

    @Test
    fun monthsAreSplitAtLocalMidnight() {
        val midnight = Calendar.startOfDayUtc(CivilDate(2026, 12, 1), 180)
        val h = Calendar.HOUR_MS
        val months = TimeSplit.byMonth(TimeSplit.split(mapOf(GAMES to listOf(Interval(midnight - h, midnight + 2 * h, 180)))))
        assertEquals(mapOf(TimeState(GAMES) to h), months[202611])
        assertEquals(mapOf(TimeState(GAMES) to 2 * h), months[202612])
    }
}
