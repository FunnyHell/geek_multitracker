package app.yearbook.ui

import androidx.compose.runtime.mutableStateListOf
import app.yearbook.domain.MediaKind

/**
 * Любая «сущность» со своей страницей. Название игры, тайтла, трека или артиста в любом месте приложения
 * открывает её страницу поверх текущего раздела; «Назад» (кнопка, жест, Esc) возвращает обратно.
 */
sealed interface Entity {
    data class Game(val id: String) : Entity
    /** Тайтл MAL по его номеру на MAL (каталог, связи, рекомендации). */
    data class Mal(val kind: MediaKind, val malId: Long) : Entity
    /** Тайтл из локальной БД (id строки mal_media) — например, из топа на Обзоре. */
    data class MalMedia(val mediaId: String) : Entity
    data class Track(val id: String) : Entity
    data class Artist(val id: String) : Entity
    data class Album(val id: String) : Entity
    /** Фильм или сериал TMDB. */
    data class Movie(val tmdbId: Long, val tv: Boolean) : Entity
    /** Крутки HoYoverse (на телефоне открываются страницей из «Игр»). */
    data object Gacha : Entity
    /** Страница общего поиска. */
    data class Search(val query: String = "") : Entity
}

/** Тайтл MAL: исторический псевдоним, страницы каталога открывают его через общую навигацию. */
typealias MalRef = Entity.Mal

class EntityNav {
    val stack = mutableStateListOf<Entity>()
    val current: Entity? get() = stack.lastOrNull()
    fun open(e: Entity) { if (stack.lastOrNull() != e) stack += e }
    fun back() { if (stack.isNotEmpty()) stack.removeAt(stack.lastIndex) }
    fun clear() = stack.clear()
}
