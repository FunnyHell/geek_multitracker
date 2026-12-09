package app.yearbook.collector.usage

/** Событие UsageStatsManager, приведённое к общему виду (Android-слой мапит ACTIVITY_RESUMED/PAUSED/STOPPED). */
data class UsageEvent(val packageName: String, val timestampMs: Long, val type: Type) {
    enum class Type { FOREGROUND, BACKGROUND, SCREEN_OFF }
}

data class AppUsageSession(val packageName: String, val startMs: Long, val endMs: Long)

/**
 * Склейка событий в сессии использования приложений из белого списка.
 * Переходы между активностями одного приложения короче [mergeGapMs] не рвут сессию;
 * выключение экрана закрывает текущую; незакрытая сессия в конце окна отдаётся как открытая (endMs = upTo).
 */
object UsageSessionBuilder {
    fun build(events: List<UsageEvent>, whitelist: Set<String>, upTo: Long, mergeGapMs: Long = 30_000, minMs: Long = 10_000): List<AppUsageSession> {
        val result = ArrayList<AppUsageSession>()
        var current: String? = null
        var start = 0L
        fun close(at: Long) {
            val pkg = current ?: return
            val last = result.lastOrNull()
            if (last != null && last.packageName == pkg && start - last.endMs <= mergeGapMs) {
                result[result.size - 1] = last.copy(endMs = at)
            } else {
                result += AppUsageSession(pkg, start, at)
            }
            current = null
        }
        for (e in events.sortedBy { it.timestampMs }) {
            when (e.type) {
                UsageEvent.Type.FOREGROUND -> {
                    if (current == e.packageName) continue
                    close(e.timestampMs)
                    if (e.packageName in whitelist) { current = e.packageName; start = e.timestampMs }
                }
                UsageEvent.Type.BACKGROUND -> if (current == e.packageName) close(e.timestampMs)
                UsageEvent.Type.SCREEN_OFF -> close(e.timestampMs)
            }
        }
        close(upTo)
        return result.filter { it.endMs - it.startMs >= minMs }
    }
}
