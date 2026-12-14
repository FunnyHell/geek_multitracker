package app.yearbook.analytics

import app.yearbook.core.Calendar
import app.yearbook.domain.ActivityCategory

/**
 * Одно состояние времени: главное занятие, а для игр — ещё и звучала ли музыка. У остальных занятий музыка на фоне
 * не выделяется: это время самого занятия. В сумме состояния дают реальное время.
 */
data class TimeState(val main: ActivityCategory, val withMusic: Boolean = false)

/** Кусок времени в одном состоянии. */
data class StateInterval(val state: TimeState, val interval: Interval)

object TimeSplit {
    /**
     * Что считать главным, если занятий сразу несколько. Музыка — только когда больше ничего нет,
     * «приложения» — фон для всего остального.
     */
    private val priority = listOf(
        ActivityCategory.GAMES, ActivityCategory.MOVIES, ActivityCategory.ANIME, ActivityCategory.MANGA, ActivityCategory.BOOKS,
        ActivityCategory.STUDY, ActivityCategory.WORKOUT, ActivityCategory.PROJECTS, ActivityCategory.VIDEO,
        ActivityCategory.OTHER, ActivityCategory.APPS, ActivityCategory.MUSIC,
    )

    /** Порядок показа: занятие без музыки, оно же с музыкой, в конце — одна музыка. */
    val order: Comparator<TimeState> = compareBy({ priority.indexOf(it.main) }, { it.withMusic })

    /** Разложить время на непересекающиеся куски: в каждый момент ровно одно состояние. */
    fun split(byCategory: Map<ActivityCategory, List<Interval>>): List<StateInterval> {
        val lanes = byCategory.mapValues { Intervals.union(it.value) }.filterValues { it.isNotEmpty() }.toList().sortedBy { priority.indexOf(it.first) }
        if (lanes.isEmpty()) return emptyList()
        val points = lanes.flatMap { (_, l) -> l.flatMap { listOf(it.start, it.end) } }.distinct().sorted()
        val at = IntArray(lanes.size)
        val result = ArrayList<StateInterval>()
        for (p in 0 until points.size - 1) {
            val start = points[p]
            val end = points[p + 1]
            var main: ActivityCategory? = null
            var offset = 0
            var music = false
            lanes.forEachIndexed { i, (category, list) ->
                while (at[i] < list.size && list[at[i]].end <= start) at[i]++
                val now = list.getOrNull(at[i])?.takeIf { it.start <= start } ?: return@forEachIndexed
                if (category == ActivityCategory.MUSIC) music = true
                if (main == null) { main = category; offset = now.offsetMin }
            }
            val m = main ?: continue
            val state = TimeState(m, music && m == ActivityCategory.GAMES)
            val last = result.lastOrNull()
            if (last != null && last.state == state && last.interval.end == start) {
                result[result.size - 1] = StateInterval(state, last.interval.copy(end = end))
            } else result += StateInterval(state, Interval(start, end, offset))
        }
        return result
    }

    fun totals(split: List<StateInterval>): Map<TimeState, Long> =
        split.groupBy { it.state }.mapValues { (_, l) -> l.sumOf { it.interval.length } }

    /** По месяцам: ключ — year * 100 + month. */
    fun byMonth(split: List<StateInterval>): Map<Int, Map<TimeState, Long>> {
        val result = HashMap<Int, MutableMap<TimeState, Long>>()
        for ((state, list) in split.groupBy { it.state }) for ((day, ms) in Intervals.byDay(list.map { it.interval })) {
            val d = Calendar.fromEpochDay(day)
            val month = result.getOrPut(d.year * 100 + d.month) { HashMap() }
            month[state] = (month[state] ?: 0L) + ms
        }
        return result
    }
}
