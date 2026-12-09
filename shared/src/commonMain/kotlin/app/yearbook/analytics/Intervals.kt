package app.yearbook.analytics

import app.yearbook.core.Calendar
import app.yearbook.core.Math2

/** Полуинтервал [start, end) в UTC ms с местным смещением момента начала. */
data class Interval(val start: Long, val end: Long, val offsetMin: Int = 0) {
    val length: Long get() = end - start
}

object Intervals {

    /**
     * Объединение пересекающихся и смежных интервалов: основа дедупликации — сессии одной игры
     * из процесс-детектора, Steam presence и с двух ПК дают одно непрерывное время.
     */
    fun union(intervals: Iterable<Interval>): List<Interval> {
        val sorted = intervals.filter { it.end > it.start }.sortedBy { it.start }
        val result = ArrayList<Interval>()
        for (i in sorted) {
            val last = result.lastOrNull()
            if (last != null && i.start <= last.end) {
                if (i.end > last.end) result[result.size - 1] = last.copy(end = i.end)
            } else {
                result += i
            }
        }
        return result
    }

    fun total(intervals: Iterable<Interval>): Long = union(intervals).sumOf { it.length }

    fun clip(intervals: Iterable<Interval>, from: Long, to: Long): List<Interval> =
        intervals.mapNotNull { i ->
            val s = maxOf(i.start, from)
            val e = minOf(i.end, to)
            if (e > s) i.copy(start = s, end = e) else null
        }

    /** Длина пересечения двух объединённых (отсортированных, непересекающихся) наборов. */
    fun overlap(a: List<Interval>, b: List<Interval>): Long {
        var i = 0
        var j = 0
        var sum = 0L
        while (i < a.size && j < b.size) {
            val s = maxOf(a[i].start, b[j].start)
            val e = minOf(a[i].end, b[j].end)
            if (e > s) sum += e - s
            if (a[i].end < b[j].end) i++ else j++
        }
        return sum
    }

    /**
     * Раскладка времени по ячейкам «день недели × час» в местном времени: интервал режется на границах часов.
     * Возвращает 7×24 миллисекунд (понедельник = 0).
     */
    fun heatmap(intervals: Iterable<Interval>): Array<LongArray> {
        val grid = Array(7) { LongArray(24) }
        for (i in intervals) {
            var t = i.start
            while (t < i.end) {
                val local = Calendar.localMs(t, i.offsetMin)
                val hourStartLocal = local - Math2.floorMod(local, Calendar.HOUR_MS)
                val next = minOf(i.end, t + (hourStartLocal + Calendar.HOUR_MS - local))
                val date = Calendar.localDate(t, i.offsetMin)
                grid[date.dayOfWeek][Calendar.localHour(t, i.offsetMin)] += next - t
                t = next
            }
        }
        return grid
    }

    /** Раскладка по местным суткам: ключ — epochDay. */
    fun byDay(intervals: Iterable<Interval>): Map<Long, Long> {
        val result = HashMap<Long, Long>()
        for (i in intervals) {
            var t = i.start
            while (t < i.end) {
                val date = Calendar.localDate(t, i.offsetMin)
                val dayEnd = Calendar.startOfDayUtc(date.plusDays(1), i.offsetMin)
                val next = minOf(i.end, dayEnd)
                result[date.epochDay] = (result[date.epochDay] ?: 0L) + (next - t)
                t = next
            }
        }
        return result
    }
}
