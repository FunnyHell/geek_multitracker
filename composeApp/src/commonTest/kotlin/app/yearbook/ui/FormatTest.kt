package app.yearbook.ui

import app.yearbook.core.CivilDate
import kotlin.test.Test
import kotlin.test.assertEquals

class FormatTest {
    @Test
    fun russianPlurals() {
        assertEquals("1 серия", Fmt.plural(1, "серия", "серии", "серий"))
        assertEquals("3 серии", Fmt.plural(3, "серия", "серии", "серий"))
        assertEquals("11 серий", Fmt.plural(11, "серия", "серии", "серий"))
        assertEquals("21 серия", Fmt.plural(21, "серия", "серии", "серий"))
        assertEquals("112 серий", Fmt.plural(112, "серия", "серии", "серий"))
        assertEquals("1 024 серии", Fmt.plural(1024, "серия", "серии", "серий"))
    }

    @Test
    fun durations() {
        assertEquals("45 мин", Fmt.hours(45 * 60_000L))
        assertEquals("2 ч 5 мин", Fmt.hours(125 * 60_000L))
        assertEquals("1 234 ч", Fmt.hours(1234 * 3_600_000L))
        assertEquals("1:02:03", Fmt.clock(3_723_000))
        assertEquals("05:07", Fmt.clock(307_000))
        assertEquals("8 декабря 2026", Fmt.date(CivilDate(2026, 12, 8)))
        assertEquals("Март 2026", Fmt.monthKey(202603))
    }
}
