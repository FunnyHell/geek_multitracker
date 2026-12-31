package app.yearbook.analytics

import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.domain.ActivityCategory

/** Строка рейтинга: игра, трек, артист, жанр, привычка… */
data class Ranked(val id: String, val name: String, val imageUrl: String? = null, val valueMs: Long, val count: Int = 0)

data class GameSoundtrack(val gameId: String, val title: String, val overlapMs: Long, val artists: List<Ranked>, val genres: List<Ranked>)

data class HabitStreak(val habitId: String, val name: String, val longestDays: Int, val currentDays: Int, val activeDays: Int)

class PeriodStats(
    val totalsByCategory: Map<ActivityCategory, Long>,
    /** Объединение всей активности (музыка на фоне игры не удваивает время). */
    val totalTrackedMs: Long,
    val gamesTotalMs: Long,
    val gamesActiveMs: Long,
    val topGames: List<Ranked>,
    val gameGenres: List<Ranked>,
    /** Дельта playtime_forever сверх найденных сессий: игра на устройствах без коллектора. */
    val unattributedSteamMs: Long,
    val musicTotalMs: Long,
    val playCount: Int,
    val topTracks: List<Ranked>,
    val topArtists: List<Ranked>,
    val topAlbums: List<Ranked>,
    val topPlaylists: List<Ranked>,
    val musicGenres: List<Ranked>,
    val animeEpisodes: Int,
    val animeEstimatedMs: Long,
    val mangaChapters: Int,
    val mangaEstimatedMs: Long,
    val topAnime: List<Ranked>,
    val topManga: List<Ranked>,
    val animeGenres: List<Ranked>,
    val mangaGenres: List<Ranked>,
    /** Время в читалках манги (приложения с категорией MANGA). */
    val mangaApps: List<Ranked>,
    val habits: List<Ranked>,
    val streaks: List<HabitStreak>,
    val heatmap: Array<LongArray>,
    /** Та же сетка по каждой категории: что именно было в этот час. Категории могут пересекаться (музыка во время игры). */
    val heatmapByCategory: Map<ActivityCategory, Array<LongArray>>,
    val byDay: Map<Long, Long>,
    /** Ключ — year * 100 + month. */
    val byMonth: Map<Int, Map<ActivityCategory, Long>>,
    val peakDay: Pair<CivilDate, Long>?,
    val peakMonth: Pair<Int, Long>?,
    val soundtracks: List<GameSoundtrack>,
    val watchedMs: Long = 0,
    val topWatched: List<Ranked> = emptyList(),
    val videoMs: Long = 0,
    val topChannels: List<Ranked> = emptyList(),
    /** YouTube Music: время, треки и артисты (артист — канал «… - Topic» из Takeout; по заголовку окна его нет). */
    /** Из YouTube Music, но трек не распознан; распознанное входит в musicTotalMs, topTracks и остальные топы. */
    val ytmMs: Long = 0,
    val ytmPlays: Int = 0,
    /** Всё время YouTube Music, вместе с распознанным. */
    val ytmTotalMs: Long = 0,
    val topYtmTracks: List<Ranked> = emptyList(),
    val topYtmArtists: List<Ranked> = emptyList(),
    /** Реальное время по состояниям («только игры», «игры с музыкой»…): сумма равна [totalTrackedMs]. */
    val byState: Map<TimeState, Long> = emptyMap(),
    /** То же по месяцам, ключ — year * 100 + month. */
    val byMonthState: Map<Int, Map<TimeState, Long>> = emptyMap(),
)

object StatsCalculator {
    /** Оценка времени на главу манги (в UI помечается как оценка). */
    const val MANGA_MS_PER_CHAPTER: Long = 5 * 60_000L
    const val DEFAULT_EPISODE_SEC: Int = 24 * 60

    fun compute(data: ActivityData, todayEpochDay: Long? = null): PeriodStats {
        val categoryIntervals = HashMap<ActivityCategory, MutableList<Interval>>()
        fun add(c: ActivityCategory, i: Interval) { categoryIntervals.getOrPut(c) { ArrayList() } += i }

        // Игры: объединение по каноническому id — сессии разных источников не складываются.
        val gameUnions = data.games.groupBy { it.gameId }.mapValues { (_, s) -> Intervals.union(s.map { it.interval }) }
        val gameMeta = data.games.associateBy { it.gameId }
        gameUnions.values.flatten().forEach { add(ActivityCategory.GAMES, it) }
        // Сессии — отрезки объединения: игра, которую одновременно видели процесс-детектор и Steam, — одна сессия, а не две.
        val topGames = gameUnions.map { (id, u) ->
            val m = gameMeta.getValue(id)
            Ranked(id, m.title, m.coverUrl, u.sumOf { it.length }, u.size)
        }.sortedByDescending { it.valueMs }
        // Активное время (фокус + не AFK) знает только процесс-детектор; у Steam presence его нет.
        val gamesActive = data.games.sumOf { (it.activeMs ?: 0L).coerceAtLeast(0) }

        val unattributed = data.steamDaily.sumOf { d ->
            val dayStart = Calendar.startOfDayUtc(d.date, data.period.offsetMin)
            val found = Intervals.total(Intervals.clip(gameUnions[d.gameId].orEmpty(), dayStart, dayStart + Calendar.DAY_MS))
            (d.minutes * 60_000L - found).coerceAtLeast(0)
        }

        data.habits.forEach { add(habitCategory(it.category), it.interval) }
        data.apps.forEach {
            add(
                when (it.category) {
                    "READER" -> ActivityCategory.BOOKS
                    "MANGA" -> ActivityCategory.MANGA
                    else -> ActivityCategory.APPS
                },
                it.interval,
            )
        }
        data.plays.forEach { add(ActivityCategory.MUSIC, it.interval) }
        data.watches.forEach { add(ActivityCategory.MOVIES, it.interval) }
        // YouTube Music — это музыка, обычный YouTube — отдельная категория.
        data.videos.forEach { add(if (it.source == "YTM") ActivityCategory.MUSIC else ActivityCategory.VIDEO, it.interval) }

        val animeRows = data.mal.filter { it.kind == "ANIME" }
        val mangaRows = data.mal.filter { it.kind == "MANGA" }
        fun animeMs(r: MalDeltaRow) = r.deltaEpisodes * (r.averageEpisodeSec ?: DEFAULT_EPISODE_SEC) * 1000L
        fun mangaMs(r: MalDeltaRow) = r.deltaChapters * MANGA_MS_PER_CHAPTER
        animeRows.forEach { add(ActivityCategory.ANIME, Interval(it.at - animeMs(it), it.at, it.offsetMin)) }
        mangaRows.forEach { add(ActivityCategory.MANGA, Interval(it.at - mangaMs(it), it.at, it.offsetMin)) }

        val totals = categoryIntervals.mapValues { Intervals.total(it.value) }
        val all = categoryIntervals.values.flatten()
        val allUnion = Intervals.union(all)
        val byDay = Intervals.byDay(allUnion)

        val byMonth = HashMap<Int, MutableMap<ActivityCategory, Long>>()
        for ((cat, list) in categoryIntervals) {
            for ((epochDay, ms) in Intervals.byDay(Intervals.union(list))) {
                val d = Calendar.fromEpochDay(epochDay)
                val m = byMonth.getOrPut(d.year * 100 + d.month) { HashMap() }
                m[cat] = (m[cat] ?: 0L) + ms
            }
        }

        val split = TimeSplit.split(categoryIntervals)
        val byMonthState = TimeSplit.byMonth(split)

        // Музыка.
        val playsByTrack = data.plays.groupBy { it.trackId }
        val topTracks = playsByTrack.map { (id, p) ->
            val first = p.first()
            Ranked(id, first.trackName + artistSuffix(data.trackArtists[id]), first.albumImage, p.sumOf { it.interval.length }, p.size)
        }.sortedByDescending { it.valueMs }
        val artistAgg = HashMap<String, Ranked>()
        val musicGenreAgg = HashMap<String, Long>()
        for (p in data.plays) {
            val artists = data.trackArtists[p.trackId].orEmpty()
            for (a in artists) {
                val prev = artistAgg[a.artistId]
                artistAgg[a.artistId] = Ranked(a.artistId, a.artistName, a.imageUrl, (prev?.valueMs ?: 0) + p.interval.length, (prev?.count ?: 0) + 1)
            }
            artists.firstOrNull()?.let { a ->
                for (g in data.artistGenres[a.artistId].orEmpty()) musicGenreAgg[g] = (musicGenreAgg[g] ?: 0L) + p.interval.length
            }
        }
        val topAlbums = data.plays.filter { it.albumId != null }.groupBy { it.albumId!! }.map { (id, p) ->
            Ranked(id, p.first().albumName ?: "", p.first().albumImage, p.sumOf { it.interval.length }, p.size)
        }.sortedByDescending { it.valueMs }
        val topPlaylists = data.plays.filter { it.contextId != null && it.contextType == "PLAYLIST" }
            .groupBy { it.contextId!! }
            .map { (id, p) -> Ranked(id, p.first().contextName ?: "", null, p.sumOf { it.interval.length }, p.size) }
            .sortedByDescending { it.valueMs }

        // Аниме и манга.
        val topAnime = animeRows.groupBy { it.mediaId }.map { (id, r) ->
            Ranked(id, r.first().title, r.first().imageUrl, r.sumOf { animeMs(it) }, r.sumOf { it.deltaEpisodes })
        }.sortedByDescending { it.valueMs }
        val topManga = mangaRows.groupBy { it.mediaId }.map { (id, r) ->
            Ranked(id, r.first().title, r.first().imageUrl, r.sumOf { mangaMs(it) }, r.sumOf { it.deltaChapters })
        }.sortedByDescending { it.valueMs }
        val animeGenreAgg = HashMap<String, Long>()
        val mangaGenreAgg = HashMap<String, Long>()
        for (r in data.mal) for (g in data.malGenres[r.mediaId].orEmpty()) {
            if (r.kind == "ANIME") animeGenreAgg[g] = (animeGenreAgg[g] ?: 0L) + animeMs(r)
            else mangaGenreAgg[g] = (mangaGenreAgg[g] ?: 0L) + mangaMs(r)
        }

        val gameGenreAgg = HashMap<String, Long>()
        for ((id, u) in gameUnions) for (g in data.gameGenres[id].orEmpty()) gameGenreAgg[g] = (gameGenreAgg[g] ?: 0L) + u.sumOf { it.length }

        val habits = data.habits.groupBy { it.habitId }.map { (id, s) ->
            Ranked(id, s.first().name, null, Intervals.total(s.map { it.interval }), s.size)
        }.sortedByDescending { it.valueMs }

        val streaks = data.habits.groupBy { it.habitId }.map { (id, s) ->
            val days = s.map { Calendar.localDate(it.interval.start, it.interval.offsetMin).epochDay }.sorted().toSet()
            streakOf(id, s.first().name, days, todayEpochDay)
        }.sortedByDescending { it.longestDays }

        return PeriodStats(
            totalsByCategory = totals,
            totalTrackedMs = allUnion.sumOf { it.length },
            gamesTotalMs = totals[ActivityCategory.GAMES] ?: 0L,
            gamesActiveMs = gamesActive,
            topGames = topGames,
            gameGenres = gameGenreAgg.toRanked(),
            unattributedSteamMs = unattributed,
            musicTotalMs = data.plays.sumOf { it.interval.length },
            playCount = data.plays.size,
            topTracks = topTracks,
            topArtists = artistAgg.values.sortedByDescending { it.valueMs },
            topAlbums = topAlbums,
            topPlaylists = topPlaylists,
            musicGenres = musicGenreAgg.toRanked(),
            animeEpisodes = animeRows.sumOf { it.deltaEpisodes },
            animeEstimatedMs = animeRows.sumOf { animeMs(it) },
            mangaChapters = mangaRows.sumOf { it.deltaChapters },
            mangaEstimatedMs = mangaRows.sumOf { mangaMs(it) },
            topAnime = topAnime,
            topManga = topManga,
            animeGenres = animeGenreAgg.toRanked(),
            mangaGenres = mangaGenreAgg.toRanked(),
            mangaApps = data.apps.filter { it.category == "MANGA" }.groupBy { it.appId }.map { (id, r) ->
                Ranked(id, r.first().label, null, Intervals.total(r.map { it.interval }), r.size)
            }.sortedByDescending { it.valueMs },
            habits = habits,
            streaks = streaks,
            heatmap = Intervals.heatmap(allUnion),
            heatmapByCategory = categoryIntervals.mapValues { Intervals.heatmap(Intervals.union(it.value)) },
            byDay = byDay,
            byMonth = byMonth,
            peakDay = byDay.maxByOrNull { it.value }?.let { Calendar.fromEpochDay(it.key) to it.value },
            peakMonth = byMonthState.mapValues { it.value.values.sum() }.maxByOrNull { it.value }?.toPair(),
            soundtracks = soundtracks(data, gameUnions, topGames.take(5)),
            watchedMs = totals[ActivityCategory.MOVIES] ?: 0L,
            topWatched = data.watches.groupBy { it.itemId }.map { (id, r) ->
                Ranked(id, r.first().title, r.first().posterUrl, r.sumOf { it.interval.length }, r.sumOf { it.episodes }.coerceAtLeast(r.size))
            }.sortedByDescending { it.valueMs },
            videoMs = totals[ActivityCategory.VIDEO] ?: 0L,
            topChannels = data.videos.filter { it.source != "YTM" }.groupBy { it.channel ?: it.title }.map { (ch, r) ->
                Ranked(ch, ch, null, r.sumOf { it.interval.length }, r.size)
            }.sortedByDescending { it.valueMs },
            ytmMs = data.videos.filter { it.source == "YTM" }.sumOf { it.interval.length },
            ytmPlays = data.videos.count { it.source == "YTM" },
            ytmTotalMs = data.videos.filter { it.source == "YTM" }.sumOf { it.interval.length } + data.plays.filter { it.service == "YTM" }.sumOf { it.interval.length },
            topYtmTracks = data.videos.filter { it.source == "YTM" }.groupBy { it.title to it.channel.orEmpty() }.map { (k, r) ->
                val (t, channel) = k
                val artist = channel.removeSuffix(" - Topic").ifBlank { null }
                Ranked("$t\n$channel", if (artist != null) "$t — $artist" else t, null, r.sumOf { it.interval.length }, r.size)
            }.sortedByDescending { it.valueMs },
            topYtmArtists = data.videos.filter { it.source == "YTM" && it.channel != null }.groupBy { it.channel!!.removeSuffix(" - Topic") }.map { (a, r) ->
                Ranked("ytma:$a", a, null, r.sumOf { it.interval.length }, r.size)
            }.sortedByDescending { it.valueMs },
            byState = TimeSplit.totals(split),
            byMonthState = byMonthState,
        )
    }

    /** «Что играло на фоне»: пересечение прослушиваний с объединённым временем каждой из топ-игр. */
    fun soundtracks(data: ActivityData, gameUnions: Map<String, List<Interval>>, games: List<Ranked>): List<GameSoundtrack> {
        val plays = data.plays.sortedBy { it.interval.start }
        return games.mapNotNull { game ->
            val union = gameUnions[game.id] ?: return@mapNotNull null
            val artistMs = HashMap<String, Pair<TrackArtist, Long>>()
            val genreMs = HashMap<String, Long>()
            var total = 0L
            var j = 0
            for (p in plays) {
                while (j < union.size && union[j].end <= p.interval.start) j++
                var k = j
                var overlap = 0L
                while (k < union.size && union[k].start < p.interval.end) {
                    overlap += minOf(union[k].end, p.interval.end) - maxOf(union[k].start, p.interval.start)
                    k++
                }
                if (overlap <= 0) continue
                total += overlap
                val artists = data.trackArtists[p.trackId].orEmpty()
                for (a in artists) artistMs[a.artistId] = a to ((artistMs[a.artistId]?.second ?: 0L) + overlap)
                artists.firstOrNull()?.let { a ->
                    for (g in data.artistGenres[a.artistId].orEmpty()) genreMs[g] = (genreMs[g] ?: 0L) + overlap
                }
            }
            if (total == 0L) null
            else GameSoundtrack(
                game.id, game.name, total,
                artistMs.values.map { (a, ms) -> Ranked(a.artistId, a.artistName, a.imageUrl, ms) }.sortedByDescending { it.valueMs }.take(5),
                genreMs.toRanked().take(5),
            )
        }
    }

    fun streakOf(id: String, name: String, days: Set<Long>, todayEpochDay: Long?): HabitStreak {
        var longest = 0
        var run = 0
        var prev: Long? = null
        for (d in days.sorted()) {
            run = if (prev != null && d == prev + 1) run + 1 else 1
            longest = maxOf(longest, run)
            prev = d
        }
        var current = 0
        if (todayEpochDay != null) {
            var d = if (todayEpochDay in days) todayEpochDay else todayEpochDay - 1
            while (d in days) { current++; d-- }
        }
        return HabitStreak(id, name, longest, current, days.size)
    }

    private fun habitCategory(c: String) = when (c) {
        "BOOK" -> ActivityCategory.BOOKS
        "STUDY" -> ActivityCategory.STUDY
        "WORKOUT" -> ActivityCategory.WORKOUT
        "PROJECT" -> ActivityCategory.PROJECTS
        else -> ActivityCategory.OTHER
    }

    private fun artistSuffix(artists: List<TrackArtist>?): String =
        if (artists.isNullOrEmpty()) "" else " — " + artists.joinToString(", ") { it.artistName }

    private fun Map<String, Long>.toRanked(): List<Ranked> =
        map { (g, ms) -> Ranked(g, g, null, ms) }.sortedByDescending { it.valueMs }
}
