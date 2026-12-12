package app.yearbook.analytics

import app.yearbook.core.CivilDate
import app.yearbook.domain.ActivityCategory
import app.yearbook.funfacts.FunFact

/** Карточки-истории экрана «Итоги». Тексты формирует UI, здесь — данные и порядок. */
sealed interface StoryCard {
    val key: String

    data class Intro(val periodLabel: String, val totalMs: Long, val activeDays: Int, override val key: String = "intro") : StoryCard
    data class CategorySplit(val totals: List<Pair<ActivityCategory, Long>>, override val key: String = "split") : StoryCard
    data class Peak(val month: Pair<Int, Long>?, val day: Pair<CivilDate, Long>?, override val key: String = "peak") : StoryCard
    data class Rhythm(val heatmap: Array<LongArray>, val peakDayOfWeek: Int, val peakHour: Int, val nightOwlShare: Double, override val key: String = "rhythm") : StoryCard
    data class TopList(val domain: Domain, val items: List<Ranked>, override val key: String = "top-${domain.name}") : StoryCard
    data class Genres(val domain: Domain, val items: List<Ranked>, override val key: String = "genres-${domain.name}") : StoryCard
    data class Soundtrack(val soundtrack: GameSoundtrack, override val key: String = "soundtrack-${soundtrack.gameId}") : StoryCard
    data class Streak(val streak: HabitStreak, override val key: String = "streak-${streak.habitId}") : StoryCard
    data class Fact(val fact: FunFact, override val key: String = "fact-${fact.id}") : StoryCard
    data class Outro(val topGame: Ranked?, val topArtist: Ranked?, val topAnime: Ranked?, val topHabit: Ranked?, override val key: String = "outro") : StoryCard

    /** Место среди друзей по общему времени: участники по убыванию, «Вы» среди них. */
    data class FriendsRank(val place: Int, val board: List<Pair<String, Long>>, override val key: String = "friends-rank") : StoryCard
    /** Самый близкий по вкусу друг и общее с ним. */
    data class FriendsMatch(val nick: String, val match: Double, val common: List<String>, override val key: String = "friends-match") : StoryCard
    /** Что объединяет компанию: позиция из топов у большинства и время каждого. */
    data class FriendsShared(val name: String, val ref: String?, val byUser: Map<String, Long>, val total: Int, override val key: String = "friends-shared") : StoryCard

    enum class Domain { GAMES, TRACKS, ARTISTS, ALBUMS, PLAYLISTS, ANIME, MANGA, HABITS, MUSIC_GENRES }
}

/** Истории про друзей: «я» — ключ [me] в [profiles]. Пусто, если друзей с профилями нет. */
fun friendStories(me: String, profiles: Map<String, app.yearbook.social.ProfilePeriod>): List<StoryCard> {
    if (profiles.size < 2 || me !in profiles) return emptyList()
    val cards = ArrayList<StoryCard>()
    val board = profiles.map { (u, p) -> u to p.totalMs }.sortedByDescending { it.second }
    cards += StoryCard.FriendsRank(board.indexOfFirst { it.first == me } + 1, board)
    val mine = profiles.getValue(me)
    profiles.filterKeys { it != me }
        .mapNotNull { (u, p) -> app.yearbook.social.tasteMatch(mine, p).overall?.let { Triple(u, it, p) } }
        .maxByOrNull { it.second }
        ?.let { (u, m, p) ->
            val common = (app.yearbook.social.commonItems(mine.games, p.games) + app.yearbook.social.commonItems(mine.artists, p.artists) +
                app.yearbook.social.commonItems(mine.anime, p.anime)).sortedByDescending { minOf(it.mineMs, it.theirsMs) }.take(3).map { it.name }
            cards += StoryCard.FriendsMatch(u, m, common)
        }
    listOf<(app.yearbook.social.ProfilePeriod) -> List<app.yearbook.social.ProfileItem>>({ it.games }, { it.artists }, { it.anime }, { it.watched })
        .flatMap { app.yearbook.social.groupCommon(profiles, it) }
        .filter { me in it.byUser }
        .maxWithOrNull(compareBy<app.yearbook.social.GroupItem> { it.byUser.size }.thenBy { it.byUser.values.sum() })
        ?.let { cards += StoryCard.FriendsShared(it.name, it.ref, it.byUser, profiles.size) }
    return cards
}

object WrappedBuilder {

    /** Порядок историй: общий объём → ритм → топы по доменам с вкраплением фактов → «саундтреки» → серии → финал. */
    fun build(periodLabel: String, stats: PeriodStats, facts: List<FunFact>, maxFacts: Int = 4): List<StoryCard> {
        val cards = ArrayList<StoryCard>()
        val factQueue = ArrayDeque(facts.distinctBy { it.topic }.take(maxFacts)) // по факту на тему, чтобы не все про музыку
        fun fact() { factQueue.removeFirstOrNull()?.let { cards += StoryCard.Fact(it) } }

        cards += StoryCard.Intro(periodLabel, stats.totalTrackedMs, stats.byDay.count { it.value > 0 })
        val split = stats.totalsByCategory.filterValues { it > 0 }.toList().sortedByDescending { it.second }
        if (split.size > 1) cards += StoryCard.CategorySplit(split)
        if (stats.peakMonth != null || stats.peakDay != null) cards += StoryCard.Peak(stats.peakMonth, stats.peakDay)
        rhythm(stats.heatmap)?.let { cards += it }
        fact()

        if (stats.topGames.isNotEmpty()) {
            cards += StoryCard.TopList(StoryCard.Domain.GAMES, stats.topGames.take(5))
            if (stats.gameGenres.isNotEmpty()) cards += StoryCard.Genres(StoryCard.Domain.GAMES, stats.gameGenres.take(5))
            fact()
        }
        if (stats.topArtists.isNotEmpty()) {
            cards += StoryCard.TopList(StoryCard.Domain.ARTISTS, stats.topArtists.take(5))
            cards += StoryCard.TopList(StoryCard.Domain.TRACKS, stats.topTracks.take(5))
            if (stats.topAlbums.isNotEmpty()) cards += StoryCard.TopList(StoryCard.Domain.ALBUMS, stats.topAlbums.take(5))
            if (stats.topPlaylists.isNotEmpty()) cards += StoryCard.TopList(StoryCard.Domain.PLAYLISTS, stats.topPlaylists.take(5))
            if (stats.musicGenres.isNotEmpty()) cards += StoryCard.Genres(StoryCard.Domain.MUSIC_GENRES, stats.musicGenres.take(5))
            fact()
        }
        stats.soundtracks.take(2).forEach { cards += StoryCard.Soundtrack(it) }
        if (stats.topAnime.isNotEmpty()) cards += StoryCard.TopList(StoryCard.Domain.ANIME, stats.topAnime.take(5))
        if (stats.topManga.isNotEmpty()) cards += StoryCard.TopList(StoryCard.Domain.MANGA, stats.topManga.take(5))
        if (stats.animeGenres.isNotEmpty()) cards += StoryCard.Genres(StoryCard.Domain.ANIME, stats.animeGenres.take(5))
        if (stats.habits.isNotEmpty()) cards += StoryCard.TopList(StoryCard.Domain.HABITS, stats.habits.take(5))
        stats.streaks.firstOrNull { it.longestDays >= 3 }?.let { cards += StoryCard.Streak(it) }
        while (factQueue.isNotEmpty()) fact()
        cards += StoryCard.Outro(stats.topGames.firstOrNull(), stats.topArtists.firstOrNull(), stats.topAnime.firstOrNull(), stats.habits.firstOrNull())
        return cards
    }

    private fun rhythm(grid: Array<LongArray>): StoryCard.Rhythm? {
        var best = -1L
        var dow = 0
        var hour = 0
        var night = 0L
        var total = 0L
        for (d in 0 until 7) for (h in 0 until 24) {
            val v = grid[d][h]
            total += v
            if (h < 5) night += v
            if (v > best) { best = v; dow = d; hour = h }
        }
        if (total == 0L) return null
        return StoryCard.Rhythm(grid, dow, hour, night.toDouble() / total)
    }
}
