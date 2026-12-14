package app.yearbook.funfacts

import app.yearbook.analytics.PeriodStats
import app.yearbook.core.MiniJson
import app.yearbook.domain.ActivityCategory
import kotlin.math.roundToLong

class FunFactDefinition(
    val id: String,
    /** Формула результата; переменные — метрики и константы факта. */
    val formula: Expr,
    val constants: Map<String, Double>,
    /** Факт показывается, только если значение формулы не меньше этого порога. */
    val minValue: Double,
    val templates: Map<String, String>,
    val weight: Double,
    /** Тема для экранов разделов: games, music, anime, manga, watch, video, workout, total. */
    val topic: String = "total",
    /** Выше этого значения факт теряет смысл (например, «доля от One Piece» больше 3). */
    val maxValue: Double = Double.POSITIVE_INFINITY,
)

class FunFact(val id: String, val text: String, val value: Double, val topic: String = "total")

/**
 * Движок «интересных фактов и эквивалентов». Конфиг — JSON: встроенный [DefaultFunFacts.JSON]
 * плюс пользовательский файл из каталога данных, записи которого заменяют встроенные по id.
 *
 * Шаблон: "{value|round1}" — подстановка с форматом: int, round1, round2, thousands;
 * доступны и метрики: "{games.hours|int}".
 */
class FunFactsEngine(definitions: List<FunFactDefinition>) {

    private val facts = definitions
    private val weights = definitions.associate { it.id to it.weight }

    /** Факты, прошедшие порог; сортировка — по весу из конфига, затем по «выразительности» числа. */
    fun evaluate(metrics: Map<String, Double>, language: String = "ru"): List<FunFact> =
        facts.mapNotNull { f ->
            val vars = { name: String -> f.constants[name] ?: metrics[name] }
            val value = try { f.formula.eval(vars) } catch (_: ExpressionException) { return@mapNotNull null }
            if (value.isNaN() || value < f.minValue || value > f.maxValue) return@mapNotNull null
            val template = f.templates[language] ?: f.templates["en"] ?: return@mapNotNull null
            FunFact(f.id, render(template) { name -> if (name == "value") value else vars(name) }, value, f.topic)
        }.sortedWith(compareByDescending<FunFact> { weights[it.id] ?: 1.0 }.thenByDescending { kotlin.math.log10(it.value + 1) })

    companion object {
        fun parse(json: String): List<FunFactDefinition> {
            val root = MiniJson.obj(MiniJson.parse(json))
            return MiniJson.arr(root["facts"]).map { item ->
                val o = MiniJson.obj(item)
                FunFactDefinition(
                    id = o["id"] as String,
                    formula = Expr.parse(o["formula"] as String),
                    constants = (o["constants"]?.let { MiniJson.obj(it) } ?: emptyMap()).mapValues { (it.value as Double) },
                    minValue = (o["minValue"] as? Double) ?: 1.0,
                    templates = MiniJson.obj(o["template"]).mapValues { it.value as String },
                    weight = (o["weight"] as? Double) ?: 1.0,
                    topic = (o["topic"] as? String) ?: "total",
                    maxValue = (o["maxValue"] as? Double) ?: Double.POSITIVE_INFINITY,
                )
            }
        }

        /** Встроенные + пользовательские (замена по id, новые добавляются). */
        fun load(userJson: String?): FunFactsEngine {
            val base = parse(DefaultFunFacts.JSON).associateBy { it.id }.toMutableMap()
            if (userJson != null) for (f in parse(userJson)) base[f.id] = f
            return FunFactsEngine(base.values.toList())
        }

        fun render(template: String, value: (String) -> Double?): String =
            Regex("\\{([a-zA-Z0-9_.]+)(?:\\|([a-z0-9]+))?\\}").replace(template) { m ->
                val v = value(m.groupValues[1]) ?: return@replace m.value
                format(v, m.groupValues[2])
            }

        fun format(v: Double, fmt: String): String = when (fmt) {
            "int" -> thousands(v.roundToLong())
            "round1" -> decimal(v, 1)
            "round2" -> decimal(v, 2)
            "thousands" -> thousands(v.roundToLong())
            else -> if (v >= 100) thousands(v.roundToLong()) else decimal(v, 1)
        }

        private fun decimal(v: Double, digits: Int): String {
            val scale = if (digits == 1) 10.0 else 100.0
            val r = (v * scale).roundToLong()
            val whole = r / scale.toLong()
            val frac = (r % scale.toLong()).toString().padStart(digits, '0')
            return if (frac.all { it == '0' }) thousands(whole) else "${thousands(whole)},$frac"
        }

        private fun thousands(n: Long): String {
            val s = kotlin.math.abs(n).toString()
            val grouped = s.reversed().chunked(3).joinToString(" ").reversed()
            return if (n < 0) "-$grouped" else grouped
        }
    }
}

/** Метрики для формул из рассчитанной статистики периода. */
object Metrics {
    private const val H = 3_600_000.0

    fun from(stats: PeriodStats): Map<String, Double> = buildMap {
        put("total.hours", stats.totalTrackedMs / H)
        put("games.hours", stats.gamesTotalMs / H)
        put("games.count", stats.topGames.size.toDouble())
        put("music.hours", (stats.musicTotalMs + stats.ytmMs) / H)
        put("watch.hours", stats.watchedMs / H)
        put("video.hours", stats.videoMs / H)
        put("music.plays", (stats.playCount + stats.ytmPlays).toDouble())
        put("music.artists", stats.topArtists.size.toDouble())
        put("anime.episodes", stats.animeEpisodes.toDouble())
        put("anime.hours", stats.animeEstimatedMs / H)
        put("manga.chapters", stats.mangaChapters.toDouble())
        put("days.active", stats.byDay.count { it.value > 0 }.toDouble())
        for (c in ActivityCategory.entries) put("category.${c.name.lowercase()}.hours", (stats.totalsByCategory[c] ?: 0L) / H)
        put("habits.longest_streak", (stats.streaks.maxOfOrNull { it.longestDays } ?: 0).toDouble())
    }
}

object DefaultFunFacts {
    // Константы — округлённые справочные величины; пользователь может переопределить их своим файлом.
    val JSON: String = """
    {
      "version": 1,
      "facts": [
        { "id": "moon_flight", "topic": "games", "formula": "games.hours / apollo_hours", "constants": { "apollo_hours": 72 },
          "template": { "ru": "За время в играх можно было {value|round1} раз долететь до Луны, как «Аполлон»",
                        "en": "Your gaming time equals {value|round1} Apollo trips to the Moon" } },
        { "id": "walk_moscow_vladivostok", "formula": "total.hours / (distance_km / speed_kmh)", "minValue": 0.05,
          "constants": { "distance_km": 9300, "speed_kmh": 5 },
          "template": { "ru": "Этого времени хватило бы, чтобы пройти {value|round2} пути пешком от Москвы до Владивостока",
                        "en": "That's {value|round2} of a walk from Moscow to Vladivostok" } },
        { "id": "trans_siberian", "formula": "total.hours / train_hours", "constants": { "train_hours": 167 },
          "template": { "ru": "Это {value|round1} поездки по Транссибу из конца в конец",
                        "en": "That's {value|round1} full Trans-Siberian rides" } },
        { "id": "war_and_peace", "topic": "music", "formula": "music.hours / book_hours", "constants": { "book_hours": 50 },
          "template": { "ru": "Под вашу музыку можно было прочитать «Войну и мир» {value|round1} раз",
                        "en": "Your music time could cover reading War and Peace {value|round1} times" } },
        { "id": "iss_orbits", "topic": "games", "formula": "games.hours * 60 / orbit_min", "minValue": 10, "constants": { "orbit_min": 92 },
          "template": { "ru": "Пока вы играли, МКС облетела Землю {value|int} раз",
                        "en": "While you played, the ISS orbited Earth {value|int} times" } },
        { "id": "sunlight", "topic": "music", "formula": "music.hours * 60 / light_min", "minValue": 10, "constants": { "light_min": 8.3 },
          "template": { "ru": "Свет от Солнца успел бы долететь до Земли {value|int} раз, пока играла музыка",
                        "en": "Sunlight could reach Earth {value|int} times during your music" } },
        { "id": "marathons", "topic": "workout", "formula": "category.workout.hours / marathon_hours", "minValue": 0.5, "constants": { "marathon_hours": 4.5 },
          "template": { "ru": "Тренировки за период — это {value|round1} марафона в любительском темпе",
                        "en": "Your workouts add up to {value|round1} amateur marathons" } },
        { "id": "lotr_extended", "topic": "anime", "formula": "anime.hours / lotr_hours", "minValue": 0.5, "constants": { "lotr_hours": 11.4 },
          "template": { "ru": "Аниме за период — как {value|round1} просмотра расширенной трилогии «Властелин колец»",
                        "en": "Your anime time equals {value|round1} extended Lord of the Rings marathons" } },
        { "id": "manga_pages", "topic": "manga", "formula": "manga.chapters * pages_per_chapter", "minValue": 50, "constants": { "pages_per_chapter": 18 },
          "template": { "ru": "Вы пролистали примерно {value|int} страниц манги",
                        "en": "You flipped through roughly {value|int} manga pages" } },
        { "id": "working_weeks", "formula": "total.hours / 40", "minValue": 1,
          "template": { "ru": "Всё отслеженное время — это {value|round1} рабочих недель по 40 часов",
                        "en": "All tracked time equals {value|round1} 40-hour work weeks" } },

        { "id": "vinyl_sides", "topic": "music", "formula": "music.hours * 60 / side_min", "minValue": 4, "constants": { "side_min": 22 },
          "template": { "ru": "На виниле это {value|int} сторон пластинок — переворачивать пришлось бы каждые 22 минуты",
                        "en": "On vinyl that's {value|int} record sides, flipping every 22 minutes" } },
        { "id": "vinyl_turns", "topic": "music", "formula": "music.hours * 60 * rpm", "minValue": 2000, "constants": { "rpm": 33.3 },
          "template": { "ru": "Пластинка на 33⅓ оборота сделала бы {value|int} оборотов",
                        "en": "A 33⅓ rpm record would spin {value|int} times" } },
        { "id": "abbey_road", "topic": "music", "formula": "music.hours * 60 / album_min", "minValue": 3, "constants": { "album_min": 47 },
          "template": { "ru": "Это {value|int} прослушиваний «Abbey Road» от начала до конца",
                        "en": "That's {value|int} full listens of Abbey Road" } },
        { "id": "bohemian", "topic": "music", "formula": "music.hours * 60 / song_min", "minValue": 10, "constants": { "song_min": 5.9 },
          "template": { "ru": "«Bohemian Rhapsody» уложилась бы сюда {value|int} раз подряд",
                        "en": "Bohemian Rhapsody could play {value|int} times back to back" } },
        { "id": "mars_signal", "topic": "music", "formula": "music.hours * 60 / signal_min", "minValue": 5, "constants": { "signal_min": 12.5 },
          "template": { "ru": "Радиосигнал успел бы {value|int} раз долететь до Марса (в среднем 12,5 минуты в одну сторону)",
                        "en": "A radio signal could reach Mars {value|int} times (12.5 minutes on average)" } },
        { "id": "heartbeats", "topic": "music", "formula": "music.hours * 60 * bpm", "minValue": 5000, "constants": { "bpm": 70 },
          "template": { "ru": "Под музыку ваше сердце ударило примерно {value|int} раз",
                        "en": "Your heart beat about {value|int} times while music played" } },
        { "id": "plays_per_day", "topic": "music", "formula": "music.plays / days.active", "minValue": 3,
          "template": { "ru": "В среднем {value|int} треков за активный день",
                        "en": "On average {value|int} tracks per active day" } },

        { "id": "witcher3", "topic": "games", "formula": "games.hours / game_hours", "minValue": 0.3, "constants": { "game_hours": 51 },
          "template": { "ru": "Этого хватило бы, чтобы {value|round1} раз пройти «Ведьмака 3» с побочными заданиями",
                        "en": "Enough to finish The Witcher 3 with side quests {value|round1} times" } },
        { "id": "flight_ny", "topic": "games", "formula": "games.hours / flight_hours", "minValue": 1, "constants": { "flight_hours": 10 },
          "template": { "ru": "Это {value|round1} перелёта Москва — Нью-Йорк",
                        "en": "That's {value|round1} Moscow — New York flights" } },
        { "id": "light_km", "topic": "games", "formula": "games.hours * 3600 * c_km_s / 1000000", "minValue": 100, "constants": { "c_km_s": 299792 },
          "template": { "ru": "Пока вы играли, свет пролетел бы {value|int} млн км",
                        "en": "While you played, light travelled {value|int} million km" } },
        { "id": "kipchoge", "topic": "games", "formula": "games.hours / marathon_hours", "minValue": 1, "constants": { "marathon_hours": 2.02 },
          "template": { "ru": "Элиуд Кипчоге пробежал бы за это время {value|int} марафонов",
                        "en": "Eliud Kipchoge could run {value|int} marathons in that time" } },
        { "id": "games_per_title", "topic": "games", "formula": "games.hours / games.count", "minValue": 1,
          "template": { "ru": "В среднем {value|round1} ч на каждую игру периода",
                        "en": "On average {value|round1} h per game this period" } },

        { "id": "one_piece", "topic": "anime", "formula": "anime.episodes / episodes", "minValue": 0.01, "maxValue": 5, "constants": { "episodes": 1100 },
          "template": { "ru": "Это {value|round2} от всего One Piece (≈1100 серий)",
                        "en": "That's {value|round2} of all of One Piece (≈1100 episodes)" } },
        { "id": "openings", "topic": "anime", "formula": "anime.episodes * op_min", "minValue": 30, "constants": { "op_min": 1.5 },
          "template": { "ru": "Одни только опенинги без пропуска — {value|int} минут",
                        "en": "Openings alone, unskipped, take {value|int} minutes" } },
        { "id": "anime_frames", "topic": "anime", "formula": "anime.hours * 3600 * fps", "minValue": 10000, "constants": { "fps": 24 },
          "template": { "ru": "Перед глазами прошло около {value|int} кадров (24 в секунду)",
                        "en": "About {value|int} frames went by at 24 fps" } },
        { "id": "harry_potter", "topic": "anime", "formula": "anime.hours / hp_hours", "minValue": 0.3, "constants": { "hp_hours": 19.7 },
          "template": { "ru": "Это {value|round1} марафона всех восьми фильмов о Гарри Поттере",
                        "en": "That's {value|round1} marathons of all eight Harry Potter films" } },

        { "id": "manga_stack", "topic": "manga", "formula": "manga.chapters * pages_per_chapter * page_mm / 1000", "minValue": 0.2,
          "constants": { "pages_per_chapter": 18, "page_mm": 0.1 },
          "template": { "ru": "Если сложить прочитанные страницы стопкой, выйдет {value|round1} м",
                        "en": "Stacked up, the pages you read would be {value|round1} m tall" } },
        { "id": "tankobon", "topic": "manga", "formula": "manga.chapters / per_volume", "minValue": 2, "constants": { "per_volume": 9 },
          "template": { "ru": "Это примерно {value|int} томов-танкобонов",
                        "en": "That's roughly {value|int} tankobon volumes" } },
        { "id": "one_piece_manga", "topic": "manga", "formula": "manga.chapters / chapters", "minValue": 0.01, "maxValue": 5, "constants": { "chapters": 1130 },
          "template": { "ru": "Это {value|round2} от всей манги One Piece (≈1130 глав)",
                        "en": "That's {value|round2} of the whole One Piece manga" } },

        { "id": "star_wars", "topic": "watch", "formula": "watch.hours / saga_hours", "minValue": 0.3, "constants": { "saga_hours": 22.5 },
          "template": { "ru": "Это {value|round1} просмотра всей саги «Звёздные войны» (девять эпизодов)",
                        "en": "That's {value|round1} runs of the nine-episode Star Wars saga" } },
        { "id": "titanic", "topic": "watch", "formula": "watch.hours / film_hours", "minValue": 1, "constants": { "film_hours": 3.25 },
          "template": { "ru": "«Титаник» можно было посмотреть {value|round1} раз",
                        "en": "You could have watched Titanic {value|round1} times" } },
        { "id": "breaking_bad", "topic": "watch", "formula": "watch.hours / show_hours", "minValue": 0.2, "constants": { "show_hours": 48.6 },
          "template": { "ru": "Это {value|round1} полного просмотра «Во все тяжкие»",
                        "en": "That's {value|round1} full Breaking Bad watches" } },
        { "id": "popcorn", "topic": "watch", "formula": "watch.hours / hours_per_bucket", "minValue": 2, "constants": { "hours_per_bucket": 2 },
          "template": { "ru": "По ведёрку попкорна на два часа — {value|int} вёдер",
                        "en": "At a bucket of popcorn per two hours — {value|int} buckets" } },

        { "id": "yt_videos", "topic": "video", "formula": "video.hours * 60 / avg_min", "minValue": 10, "constants": { "avg_min": 11.7 },
          "template": { "ru": "Это около {value|int} роликов средней длины (11,7 минуты)",
                        "en": "That's about {value|int} average-length videos" } },
        { "id": "me_at_the_zoo", "topic": "video", "formula": "video.hours * 3600 / clip_sec", "minValue": 100, "constants": { "clip_sec": 19 },
          "template": { "ru": "Первое видео YouTube «Me at the zoo» (19 секунд) поместилось бы сюда {value|int} раз",
                        "en": "YouTube's first video, Me at the zoo, fits in {value|int} times" } },

        { "id": "sleep_cycles", "formula": "total.hours * 60 / cycle_min", "minValue": 10, "constants": { "cycle_min": 90 },
          "template": { "ru": "Это {value|int} полных циклов сна по полтора часа",
                        "en": "That's {value|int} full 90-minute sleep cycles" } },
        { "id": "earth_orbit", "formula": "total.hours * kmh", "minValue": 100000, "constants": { "kmh": 107000 },
          "template": { "ru": "За это время Земля пролетела по орбите {value|int} км",
                        "en": "Meanwhile Earth travelled {value|int} km along its orbit" } },
        { "id": "equator_drive", "formula": "total.hours * kmh / equator_km", "minValue": 0.05, "constants": { "kmh": 90, "equator_km": 40075 },
          "template": { "ru": "На машине со скоростью 90 км/ч это {value|round2} кругосветки по экватору",
                        "en": "Driving at 90 km/h that's {value|round2} trips around the equator" } },
        { "id": "bamboo", "formula": "total.hours * cm_per_hour / 100", "minValue": 1, "constants": { "cm_per_hour": 3.8 },
          "template": { "ru": "Самый быстрый бамбук вырос бы за это время на {value|round1} м",
                        "en": "The fastest bamboo would grow {value|round1} m in that time" } },
        { "id": "pluto_light", "formula": "total.hours / light_hours", "minValue": 2, "constants": { "light_hours": 5.5 },
          "template": { "ru": "Солнечный свет успел бы {value|int} раз долететь до Плутона",
                        "en": "Sunlight could reach Pluto {value|int} times" } },
        { "id": "nonstop_days", "formula": "total.hours / 24", "minValue": 1,
          "template": { "ru": "Без перерывов это {value|round1} суток",
                        "en": "Non-stop, that's {value|round1} days" } },
        { "id": "longest_streak", "formula": "habits.longest_streak", "minValue": 3,
          "template": { "ru": "Самая длинная серия привычки — {value|int} дней подряд",
                        "en": "Your longest habit streak is {value|int} days" } },
        { "id": "workout_kcal", "topic": "workout", "formula": "category.workout.hours * kcal_per_hour", "minValue": 300, "constants": { "kcal_per_hour": 400 },
          "template": { "ru": "Тренировки сожгли примерно {value|int} ккал при умеренной нагрузке",
                        "en": "Workouts burned roughly {value|int} kcal" } }
      ]
    }
    """.trimIndent()
}
