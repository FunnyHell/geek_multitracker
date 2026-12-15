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
    /** Что слушали, во что играли или что смотрели в этом жанре. */
    data class Genre(val domain: app.yearbook.domain.GenreDomain, val name: String) : Entity
    /** Выбор трека для названия из YouTube Music. */
    data class YtMatch(val title: String, val channel: String) : Entity
    /** Фильм или сериал TMDB. */
    data class Movie(val tmdbId: Long, val tv: Boolean) : Entity
    /** Крутки HoYoverse и Wuthering Waves (на телефоне открываются страницей из «Игр»). */
    data object Gacha : Entity
    /** Статистика Deadlock. */
    data object Deadlock : Entity
    /** Статистика другого игрока Deadlock. */
    data class DeadlockPlayer(val accountId: Long) : Entity
    /** Друзья: заявки, список, свой профиль (на телефоне — из настроек аккаунта). */
    data object Friends : Entity
    /** Расхождения своего списка аниме и манги с MyAnimeList. */
    data object MalMerge : Entity
    /** Сравнение компании: вы и несколько друзей сразу (пустой список — все, кто делится статистикой). */
    data class Compare(val nicks: List<String> = emptyList()) : Entity
    /** Сравнение с другом. */
    data class Friend(val nick: String) : Entity
    /** Страница общего поиска. */
    data class Search(val query: String = "") : Entity
}

/** Тайтл MAL: исторический псевдоним, страницы каталога открывают его через общую навигацию. */
typealias MalRef = Entity.Mal

class EntityNav {
    val stack = mutableStateListOf<Entity>()
    /** Закрытые кнопкой «назад» — для «вперёд» (боковые кнопки мыши), как в браузере. */
    private val forwardStack = mutableStateListOf<Entity>()
    val current: Entity? get() = stack.lastOrNull()
    fun open(e: Entity) {
        app.yearbook.log.Log.d("ui") { "страница: ${e::class.simpleName}" }
        if (stack.lastOrNull() != e) { stack += e; forwardStack.clear() }
    }
    fun back() { if (stack.isNotEmpty()) forwardStack += stack.removeAt(stack.lastIndex) }
    fun forward() { if (forwardStack.isNotEmpty()) stack += forwardStack.removeAt(forwardStack.lastIndex) }
    fun clear() { stack.clear(); forwardStack.clear() }
}
