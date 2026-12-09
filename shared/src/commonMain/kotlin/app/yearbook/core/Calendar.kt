package app.yearbook.core

/**
 * Календарная арифметика без зависимостей (алгоритм days-from-civil Говарда Хиннанта).
 * Аналитика работает в местном времени момента активности: epoch ms + utc_offset_min этой записи.
 */
data class CivilDate(val year: Int, val month: Int, val day: Int) : Comparable<CivilDate> {
    val epochDay: Long get() = Calendar.toEpochDay(year, month, day)

    /** 0 = понедельник … 6 = воскресенье. */
    val dayOfWeek: Int get() = Math2.floorMod(epochDay + 3, 7).toInt()

    fun plusDays(n: Long): CivilDate = Calendar.fromEpochDay(epochDay + n)

    override fun compareTo(other: CivilDate): Int = epochDay.compareTo(other.epochDay)

    override fun toString(): String =
        "${year.toString().padStart(4, '0')}-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"

    companion object {
        fun parse(iso: String): CivilDate {
            val p = iso.substring(0, 10).split("-")
            return CivilDate(p[0].toInt(), p[1].toInt(), p[2].toInt())
        }
    }
}

object Calendar {
    const val DAY_MS = 86_400_000L
    const val HOUR_MS = 3_600_000L
    const val MINUTE_MS = 60_000L

    fun toEpochDay(year: Int, month: Int, day: Int): Long {
        val y = if (month <= 2) year - 1 else year
        val era = Math2.floorDiv(y.toLong(), 400)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }

    fun fromEpochDay(epochDay: Long): CivilDate {
        val z = epochDay + 719_468
        val era = Math2.floorDiv(z, 146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        return CivilDate(y, m, d)
    }

    fun localMs(utcMs: Long, offsetMin: Int): Long = utcMs + offsetMin * MINUTE_MS

    fun localDate(utcMs: Long, offsetMin: Int): CivilDate =
        fromEpochDay(Math2.floorDiv(localMs(utcMs, offsetMin), DAY_MS))

    fun localHour(utcMs: Long, offsetMin: Int): Int =
        (Math2.floorMod(localMs(utcMs, offsetMin), DAY_MS) / HOUR_MS).toInt()

    /** Начало местных суток в UTC ms. */
    fun startOfDayUtc(date: CivilDate, offsetMin: Int): Long = date.epochDay * DAY_MS - offsetMin * MINUTE_MS

    fun daysInMonth(year: Int, month: Int): Int =
        (toEpochDay(if (month == 12) year + 1 else year, if (month == 12) 1 else month + 1, 1) - toEpochDay(year, month, 1)).toInt()
}

object Math2 {
    fun floorDiv(a: Long, b: Long): Long { val q = a / b; return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q }
    fun floorMod(a: Long, b: Long): Long = a - floorDiv(a, b) * b
}

/** Полуинтервал [start, end) в UTC ms; offsetMin — смещение, по которому строились границы. */
data class Period(val start: Long, val end: Long, val label: String, val offsetMin: Int = 0) {
    val startDate: CivilDate get() = Calendar.localDate(start, offsetMin)
    val endDateExclusive: CivilDate get() = Calendar.localDate(end, offsetMin)

    val durationMs: Long get() = end - start

    companion object {
        fun year(year: Int, offsetMin: Int) = Period(
            Calendar.startOfDayUtc(CivilDate(year, 1, 1), offsetMin),
            Calendar.startOfDayUtc(CivilDate(year + 1, 1, 1), offsetMin),
            year.toString(),
            offsetMin,
        )

        fun month(year: Int, month: Int, offsetMin: Int): Period {
            val next = if (month == 12) CivilDate(year + 1, 1, 1) else CivilDate(year, month + 1, 1)
            return Period(
                Calendar.startOfDayUtc(CivilDate(year, month, 1), offsetMin),
                Calendar.startOfDayUtc(next, offsetMin),
                "$year-${month.toString().padStart(2, '0')}",
                offsetMin,
            )
        }
    }
}
