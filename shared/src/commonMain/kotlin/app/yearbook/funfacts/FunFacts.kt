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
)

class FunFact(val id: String, val text: String, val value: Double)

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
            if (value.isNaN() || value < f.minValue) return@mapNotNull null
            val template = f.templates[language] ?: f.templates["en"] ?: return@mapNotNull null
            FunFact(f.id, render(template) { name -> if (name == "value") value else vars(name) }, value)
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
            Regex("\\{([a-zA-Z0-9_.]+)(?:\\|([a-z0-9]+))?}").replace(template) { m ->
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
        put("music.hours", stats.musicTotalMs / H)
        put("music.plays", stats.playCount.toDouble())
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
        { "id": "moon_flight", "formula": "games.hours / apollo_hours", "constants": { "apollo_hours": 72 },
          "template": { "ru": "За время в играх можно было {value|round1} раз долететь до Луны, как «Аполлон»",
                        "en": "Your gaming time equals {value|round1} Apollo trips to the Moon" } },
        { "id": "walk_moscow_vladivostok", "formula": "total.hours / (distance_km / speed_kmh)", "minValue": 0.05,
          "constants": { "distance_km": 9300, "speed_kmh": 5 },
          "template": { "ru": "Этого времени хватило бы, чтобы пройти {value|round2} пути пешком от Москвы до Владивостока",
                        "en": "That's {value|round2} of a walk from Moscow to Vladivostok" } },
        { "id": "trans_siberian", "formula": "total.hours / train_hours", "constants": { "train_hours": 167 },
          "template": { "ru": "Это {value|round1} поездки по Транссибу из конца в конец",
                        "en": "That's {value|round1} full Trans-Siberian rides" } },
        { "id": "war_and_peace", "formula": "music.hours / book_hours", "constants": { "book_hours": 50 },
          "template": { "ru": "Под вашу музыку можно было прочитать «Войну и мир» {value|round1} раз",
                        "en": "Your music time could cover reading War and Peace {value|round1} times" } },
        { "id": "iss_orbits", "formula": "games.hours * 60 / orbit_min", "minValue": 10, "constants": { "orbit_min": 92 },
          "template": { "ru": "Пока вы играли, МКС облетела Землю {value|int} раз",
                        "en": "While you played, the ISS orbited Earth {value|int} times" } },
        { "id": "sunlight", "formula": "music.hours * 60 / light_min", "minValue": 10, "constants": { "light_min": 8.3 },
          "template": { "ru": "Свет от Солнца успел бы долететь до Земли {value|int} раз, пока играла музыка",
                        "en": "Sunlight could reach Earth {value|int} times during your music" } },
        { "id": "marathons", "formula": "category.workout.hours / marathon_hours", "minValue": 0.5, "constants": { "marathon_hours": 4.5 },
          "template": { "ru": "Тренировки за период — это {value|round1} марафона в любительском темпе",
                        "en": "Your workouts add up to {value|round1} amateur marathons" } },
        { "id": "lotr_extended", "formula": "anime.hours / lotr_hours", "minValue": 0.5, "constants": { "lotr_hours": 11.4 },
          "template": { "ru": "Аниме за период — как {value|round1} просмотра расширенной трилогии «Властелин колец»",
                        "en": "Your anime time equals {value|round1} extended Lord of the Rings marathons" } },
        { "id": "manga_pages", "formula": "manga.chapters * pages_per_chapter", "minValue": 50, "constants": { "pages_per_chapter": 18 },
          "template": { "ru": "Вы пролистали примерно {value|int} страниц манги",
                        "en": "You flipped through roughly {value|int} manga pages" } },
        { "id": "working_weeks", "formula": "total.hours / 40", "minValue": 1,
          "template": { "ru": "Всё отслеженное время — это {value|round1} рабочих недель по 40 часов",
                        "en": "All tracked time equals {value|round1} 40-hour work weeks" } }
      ]
    }
    """.trimIndent()
}
