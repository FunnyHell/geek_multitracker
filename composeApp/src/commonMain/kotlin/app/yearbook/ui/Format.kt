package app.yearbook.ui

import app.yearbook.core.CivilDate
import app.yearbook.domain.ActivityCategory
import app.yearbook.domain.HabitCategory

/** Форматирование и строки интерфейса (русский). */
object Fmt {
    private const val H = 3_600_000L

    fun hours(ms: Long): String {
        val h = ms / H
        val m = (ms % H) / 60_000
        return when {
            h >= 100 -> "${grouped(h)} ч"
            h > 0 -> if (m > 0) "$h ч $m мин" else "$h ч"
            else -> "$m мин"
        }
    }

    fun hoursShort(ms: Long): String {
        val h = ms.toDouble() / H
        return if (h >= 10) "${grouped(h.toLong())} ч" else "${(h * 10).toLong() / 10.0} ч".replace('.', ',')
    }

    fun clock(ms: Long): String {
        val s = ms / 1000
        val hh = s / 3600
        val mm = (s % 3600) / 60
        val ss = s % 60
        return if (hh > 0) "$hh:${mm.pad()}:${ss.pad()}" else "${mm.pad()}:${ss.pad()}"
    }

    private fun Long.pad() = toString().padStart(2, '0')

    /** Кодирование для query-параметра URL (UTF-8, всё кроме букв и цифр ASCII — %XX). */
    fun urlEncode(s: String): String = s.encodeToByteArray().joinToString("") { b ->
        val c = b.toInt().toChar()
        if (b >= 0 && (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9')) c.toString() else "%" + (b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0')
    }

    fun grouped(n: Long): String = n.toString().reversed().chunked(3).joinToString(" ").reversed()

    val months = listOf("январь", "февраль", "март", "апрель", "май", "июнь", "июль", "август", "сентябрь", "октябрь", "ноябрь", "декабрь")
    val monthsShort = listOf("янв", "фев", "мар", "апр", "май", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
    val monthsGenitive = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")
    val weekdaysShort = listOf("пн", "вт", "ср", "чт", "пт", "сб", "вс")
    val weekdays = listOf("понедельник", "вторник", "среда", "четверг", "пятница", "суббота", "воскресенье")

    fun date(d: CivilDate) = "${d.day} ${monthsGenitive[d.month - 1]} ${d.year}"

    fun monthKey(key: Int) = "${months[key % 100 - 1].replaceFirstChar { it.uppercase() }} ${key / 100}"

    fun category(c: ActivityCategory) = when (c) {
        ActivityCategory.GAMES -> "Игры"
        ActivityCategory.MUSIC -> "Музыка"
        ActivityCategory.ANIME -> "Аниме"
        ActivityCategory.MANGA -> "Манга"
        ActivityCategory.BOOKS -> "Книги"
        ActivityCategory.STUDY -> "Учёба"
        ActivityCategory.WORKOUT -> "Тренировки"
        ActivityCategory.PROJECTS -> "Проекты"
        ActivityCategory.MOVIES -> "Кино и сериалы"
        ActivityCategory.VIDEO -> "YouTube"
        ActivityCategory.APPS -> "Приложения"
        ActivityCategory.OTHER -> "Другое"
    }

    /** «Игры с музыкой», «Только музыка», «Игры» — см. [app.yearbook.analytics.TimeState]. */
    fun state(s: app.yearbook.analytics.TimeState) = when {
        s.withMusic -> category(s.main) + " с музыкой"
        s.main == ActivityCategory.MUSIC -> "Только музыка"
        s.main == ActivityCategory.GAMES -> "Только игры"
        else -> category(s.main)
    }

    /** Доля в процентах; ненулевое меньше процента — «<1%». */
    fun percent(part: Long, total: Long): String {
        val p = if (total <= 0) 0.0 else part * 100.0 / total
        return if (p > 0 && p < 1) "<1%" else "${kotlin.math.round(p).toInt()}%"
    }

    fun habitCategory(c: HabitCategory) = when (c) {
        HabitCategory.BOOK -> "Книги"
        HabitCategory.STUDY -> "Учёба"
        HabitCategory.WORKOUT -> "Тренировки"
        HabitCategory.PROJECT -> "Пет-проект"
        HabitCategory.CUSTOM -> "Своё"
    }

    /** Склонение: 1 серия, 2 серии, 5 серий. */
    fun plural(n: Long, one: String, few: String, many: String): String {
        val m10 = n % 10
        val m100 = n % 100
        val w = when {
            m10 == 1L && m100 != 11L -> one
            m10 in 2..4 && m100 !in 12..14 -> few
            else -> many
        }
        return "${grouped(n)} $w"
    }
}
