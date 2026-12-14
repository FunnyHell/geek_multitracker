package app.yearbook.ui

/** Элемент настраиваемой раскладки: раздел меню или плитка обзора. */
data class LayoutItem<T>(val value: T, val visible: Boolean = true, val size: Int = 0)

/**
 * Раскладка, которую меняет пользователь: порядок, скрытое и размеры. Хранится строкой в настройках устройства
 * (`GAMES,-MUSIC,TIMELINE:2`: минус — скрыто, число — размер), поэтому у ПК и телефона она своя.
 */
object Layout {
    /**
     * Прочитать раскладку поверх [defaults]. Неизвестные имена пропускаются, а то, чего в строке ещё нет (появилось
     * в новой версии), встаёт после своего соседа по умолчанию — обновление не ломает порядок и не прячет новое.
     */
    fun <T : Enum<T>> decode(text: String?, defaults: List<LayoutItem<T>>): List<LayoutItem<T>> {
        if (text.isNullOrBlank()) return defaults
        val byName = defaults.associateBy { it.value.name }
        val result = text.split(',').mapNotNull { part ->
            val visible = !part.startsWith("-")
            val name = part.removePrefix("-").substringBefore(':')
            byName[name]?.let { d -> LayoutItem(d.value, visible, part.substringAfter(':', "").toIntOrNull() ?: d.size) }
        }.distinctBy { it.value }.toMutableList()
        defaults.forEachIndexed { i, d ->
            if (result.any { it.value == d.value }) return@forEachIndexed
            val before = defaults.take(i).asReversed().firstNotNullOfOrNull { p -> result.indexOfFirst { it.value == p.value }.takeIf { it >= 0 } }
            result.add(if (before == null) 0 else before + 1, d)
        }
        return result
    }

    fun <T : Enum<T>> encode(items: List<LayoutItem<T>>): String =
        items.joinToString(",") { (if (it.visible) "" else "-") + it.value.name + (if (it.size > 0) ":${it.size}" else "") }

    /** Поставить [value] на место [target]: сдвигаются только те, кто между ними. */
    fun <T> move(items: List<LayoutItem<T>>, value: T, target: T): List<LayoutItem<T>> {
        val from = items.indexOfFirst { it.value == value }
        val to = items.indexOfFirst { it.value == target }
        if (from < 0 || to < 0 || from == to) return items
        return items.toMutableList().apply { add(to, removeAt(from)) }
    }

    /** Сдвинуть на один видимый элемент назад или вперёд: через скрытые перескакивает, их в списке не видно. */
    fun <T> step(items: List<LayoutItem<T>>, value: T, forward: Boolean): List<LayoutItem<T>> {
        val shown = items.filter { it.visible }.map { it.value }
        val next = shown.getOrNull(shown.indexOf(value) + if (forward) 1 else -1) ?: return items
        return move(items, value, next)
    }

    fun <T> update(items: List<LayoutItem<T>>, value: T, change: (LayoutItem<T>) -> LayoutItem<T>): List<LayoutItem<T>> =
        items.map { if (it.value == value) change(it) else it }
}

/** Ширина плитки обзора. */
enum class TileSize(val code: Int, val title: String) {
    SMALL(1, "1 колонка"), WIDE(2, "2 колонки"), FULL(3, "Вся ширина");

    val next: TileSize get() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun of(code: Int) = entries.firstOrNull { it.code == code } ?: SMALL
    }
}

enum class OverviewTile(val title: String, val size: TileSize = TileSize.SMALL, val shown: Boolean = true) {
    TIME("Время", TileSize.FULL),
    CATEGORIES("Куда ушло время"),
    /** То же, что круг, но полосами. */
    BARS("Занятия полосами", shown = false),
    TIMELINE("По месяцам и дням", TileSize.WIDE),
    RHYTHM("Ритм недели"),
    NOW("Друзья сейчас", shown = false),
    GAMES("Игры"),
    GAME_GENRES("Жанры игр", shown = false),
    ARTISTS("Артисты"),
    TRACKS("Треки", shown = false),
    ALBUMS("Альбомы", shown = false),
    MUSIC_GENRES("Жанры музыки", shown = false),
    ANIME("Аниме"),
    MANGA("Манга", shown = false),
    MOVIES("Кино и сериалы", shown = false),
    HABITS("Привычки"),
    STEAM("Steam вне трекера"),
    FACTS("Интересные факты"),
    ;

    companion object {
        val defaults = entries.map { LayoutItem(it, it.shown, it.size.code) }
    }
}

object Sections {
    /** Разделы, которые можно скрыть и переставить. «Обзор», «Настройки» и «Профиль» есть всегда. */
    val menu = listOf(
        Destination.GAMES, Destination.MUSIC, Destination.ANIME, Destination.MANGA, Destination.MOVIES,
        Destination.GACHA, Destination.HABITS, Destination.WRAPPED, Destination.FRIENDS,
    )
    /** Из чего собирается нижняя панель телефона (после «Обзора»). */
    val phone = listOf(
        Destination.GAMES, Destination.MEDIA, Destination.HABITS, Destination.WRAPPED, Destination.MUSIC, Destination.ANIME,
        Destination.MANGA, Destination.MOVIES, Destination.GACHA, Destination.FRIENDS,
    )
    /** Вкладки «Медиа» на телефоне. */
    val media = listOf(Destination.MUSIC, Destination.ANIME, Destination.MANGA, Destination.MOVIES)
    /** Пунктов в нижней панели, вместе с «Обзором»: больше не помещается. */
    const val PHONE_LIMIT = 5

    fun menuDefaults(gacha: Boolean) = menu.map { LayoutItem(it, it != Destination.GACHA || gacha) }
    val phoneDefaults = phone.mapIndexed { i, d -> LayoutItem(d, i < PHONE_LIMIT - 1) }

    /** Нижняя панель: «Обзор» и выбранное, кроме скрытых разделов. «Медиа» нужна, пока есть хоть одна её вкладка. */
    fun phoneBar(phone: List<LayoutItem<Destination>>, visible: Set<Destination>): List<Destination> =
        listOf(Destination.OVERVIEW) + phone.filter { it.visible }.map { it.value }
            .filter { d -> if (d == Destination.MEDIA) media.any { it in visible } else d in visible }.take(PHONE_LIMIT - 1)

    /** Куда вести, если раздела нет в текущей раскладке (окно сузили, раздел скрыли). */
    fun resolve(wanted: Destination, compact: Boolean, visible: Set<Destination>): Destination = when {
        wanted == Destination.MEDIA && !compact -> media.firstOrNull { it in visible } ?: Destination.OVERVIEW
        wanted == Destination.MEDIA -> if (media.any { it in visible }) wanted else Destination.OVERVIEW
        wanted in menu && wanted !in visible -> Destination.OVERVIEW
        else -> wanted
    }
}
