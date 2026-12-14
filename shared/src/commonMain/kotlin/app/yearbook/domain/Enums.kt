package app.yearbook.domain

// Имена констант хранятся в БД и передаются при синхронизации — переименовывать нельзя.

enum class Provider { STEAM, SPOTIFY, MAL, IGDB, RAWG }

enum class SessionKind { GAME, APP, HABIT }

enum class SessionSource {
    /** Процесс/окно на десктопе. */
    PROCESS,
    /** Поле gameid в GetPlayerSummaries. */
    STEAM_PRESENCE,
    /** UsageStatsManager на Android. */
    ANDROID_USAGE,
    /** Таймер ручного трекера. */
    TIMER,
    /** Ручной ввод задним числом. */
    MANUAL,
}

enum class GamePlatform { PC, STEAM_DECK, ANDROID, PS1, PS2, PS3, PSP, SWITCH, WII, GAMECUBE, OTHER }

enum class GameMatchKind {
    /** Имя исполняемого файла без учёта регистра: "GenshinImpact.exe". */
    PROCESS_NAME,
    /** Glob по полному пути: "D:/Games/**/Game.exe". */
    PROCESS_PATH_GLOB,
    /** Regex по заголовку окна процесса. */
    WINDOW_TITLE_REGEX,
    /** Имя пакета Android. */
    ANDROID_PACKAGE,
}

enum class GenreDomain { GAME, MUSIC, ANIME, MANGA }

/** READER — книги, MANGA — читалки манги/комиксов (время идёт в «Мангу»). */
enum class AppCategory { GAME, READER, MANGA, OTHER }

enum class HabitCategory { BOOK, STUDY, WORKOUT, PROJECT, CUSTOM }

enum class HabitUnit { TIME, COUNT, PAGES }

enum class PlaySource { RECENTLY_PLAYED, LIVE, EXPORT }

enum class PlaybackContextType { PLAYLIST, ALBUM, ARTIST, SHOW, COLLECTION, RADIO, UNKNOWN }

enum class MediaKind { ANIME, MANGA }

enum class MalListStatus { WATCHING, READING, COMPLETED, ON_HOLD, DROPPED, PLAN_TO_WATCH, PLAN_TO_READ }

/** Категории верхнего уровня для распределения времени. */
enum class ActivityCategory { GAMES, MUSIC, ANIME, MANGA, BOOKS, STUDY, WORKOUT, PROJECTS, MOVIES, VIDEO, APPS, OTHER }
