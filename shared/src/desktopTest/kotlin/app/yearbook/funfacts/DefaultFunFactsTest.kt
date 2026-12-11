package app.yearbook.funfacts

import kotlin.test.Test
import kotlin.test.assertTrue

class DefaultFunFactsTest {
    private val metrics = mapOf(
        "total.hours" to 900.0, "games.hours" to 300.0, "games.count" to 12.0, "music.hours" to 250.0, "music.plays" to 4000.0,
        "music.artists" to 300.0, "anime.episodes" to 200.0, "anime.hours" to 80.0, "manga.chapters" to 400.0, "days.active" to 90.0,
        "watch.hours" to 60.0, "video.hours" to 40.0, "category.workout.hours" to 20.0, "habits.longest_streak" to 14.0,
    )

    @Test
    fun everyDefaultFactRendersWithTopic() {
        val defs = FunFactsEngine.parse(DefaultFunFacts.JSON)
        assertTrue(defs.size >= 40, "фактов мало: ${defs.size}")
        val facts = FunFactsEngine(defs).evaluate(metrics)
        assertTrue(facts.size >= 35, "сработало только ${facts.size}: не хватает ${defs.map { it.id } - facts.map { it.id }.toSet()}")
        facts.forEach { assertTrue('{' !in it.text, "не подставлено: ${it.text}") }
        val topics = facts.map { it.topic }.toSet()
        assertTrue(topics.containsAll(listOf("music", "games", "anime", "manga", "watch", "video", "total")), "темы: $topics")
        assertTrue(facts.count { it.topic == "music" } >= 5, "для музыки должно быть из чего выбирать")
    }

    @Test
    fun maxValueHidesNonsense() {
        val facts = FunFactsEngine.load(null).evaluate(metrics + ("anime.episodes" to 50_000.0))
        assertTrue(facts.none { it.id == "one_piece" }, "45 One Piece — уже не факт")
    }
}
