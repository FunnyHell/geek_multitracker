package app.yearbook.analytics

import app.yearbook.domain.GenreDomain

/**
 * Отбор: раздел и, если заданы, жанр и источник. Источник музыки — SPOTIFY или YTM (см. [PlayRow.service]),
 * игр — имя SessionSource; у аниме и манги источника нет.
 */
data class ActivityFilter(val domain: GenreDomain, val genre: String? = null, val source: String? = null) {
    val isEmpty: Boolean get() = genre == null && source == null

    /** Без учёта регистра: один и тот же жанр в разных каталогах пишут по-разному. */
    fun fits(genres: List<String>?): Boolean = genre == null || genres.orEmpty().any { it.equals(genre, ignoreCase = true) }
}

/** Жанр трека — жанры его первого исполнителя: так же считается «Жанры» в статистике, и суммы сходятся. */
fun ActivityData.genresOfTrack(trackId: String): List<String> =
    trackArtists[trackId]?.firstOrNull()?.let { artistGenres[it.artistId] }.orEmpty()

/** Тот же срез данных, но только по одному разделу и отбору: из него [StatsCalculator] считает топы и время жанра. */
fun ActivityData.narrow(f: ActivityFilter): ActivityData {
    val music = f.domain == GenreDomain.MUSIC
    val kind = f.domain.name
    return ActivityData(
        period = period,
        games = if (f.domain != GenreDomain.GAME) emptyList() else games.filter {
            f.fits(gameGenres[it.gameId]) && (f.source == null || it.source.name == f.source)
        },
        habits = emptyList(),
        apps = emptyList(),
        plays = if (!music) emptyList() else plays.filter {
            f.fits(genresOfTrack(it.trackId)) && (f.source == null || it.service == f.source)
        },
        trackArtists = trackArtists,
        artistGenres = artistGenres,
        gameGenres = gameGenres,
        mal = if (f.domain != GenreDomain.ANIME && f.domain != GenreDomain.MANGA) emptyList()
        else mal.filter { it.kind == kind && f.fits(malGenres[it.mediaId]) },
        malGenres = malGenres,
        steamDaily = emptyList(),
        // Нераспознанное из YouTube Music: жанр неизвестен, поэтому остаётся только без отбора по жанру.
        videos = if (music && f.genre == null && f.source != "SPOTIFY") videos.filter { it.source == "YTM" } else emptyList(),
    )
}
