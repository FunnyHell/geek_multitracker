package app.yearbook.deadlock

import app.yearbook.collector.deadlock.Deadlock
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeadlockTest {
    private fun m(id: Long, hero: Int, team: Int, result: Int, start: Long, k: Int = 5, d: Int = 2, a: Int = 10, mode: Int = 4) = Deadlock.parseMatch(
        Json.parseToJsonElement(
            """{"match_id":$id,"hero_id":$hero,"player_team":$team,"match_result":$result,"start_time":$start,"match_duration_s":1800,
               "match_mode":$mode,"player_kills":$k,"player_deaths":$d,"player_assists":$a,"net_worth":30000,"last_hits":150,"denies":10,
               "hero_level":30,"ranked_display_badge":75,"abandoned_time_s":null}""",
        ),
    )!!

    @Test
    fun winIsTeamEqualsResult() {
        assertEquals(true, m(1, 1, 0, 0, 0).win)
        assertEquals(false, m(1, 1, 1, 0, 0).win)
        assertEquals(1000.0, m(1, 1, 0, 0, 0).soulsPerMin)
    }

    @Test
    fun computesStreaksHeroesAndBuckets() {
        // Новые сверху: W W L W (по времени: W, L, W, W) → текущая серия +2.
        val ms = listOf(m(4, 1, 0, 0, 400), m(3, 1, 0, 0, 300), m(2, 2, 0, 1, 200), m(1, 1, 0, 0, 100))
        val r = Deadlock.compute(1, ms, emptyMap(), emptyMap(), 0)
        assertEquals(4, r.matches); assertEquals(3, r.wins)
        assertEquals(2, r.streakNow); assertEquals(2, r.bestWinStreak); assertEquals(1, r.worstLossStreak)
        assertEquals(1, r.heroes.first().heroId); assertEquals(3, r.heroes.first().matches)
        assertEquals(4, r.byHour[0].matches) // 1970-01-01 00:xx UTC
        assertEquals(4, r.byWeekday[3].matches) // четверг
        assertEquals(4, r.byLength[1].matches) // 30 мин → «25–35»
    }

    @Test
    fun accountIdsAndRanks() {
        assertEquals(743387086L, Deadlock.accountId("https://steamcommunity.com/profiles/76561198703652814/"))
        assertEquals(743387086L, Deadlock.accountId("76561198703652814"))
        assertEquals(743387086L, Deadlock.accountId("743387086"))
        assertNull(Deadlock.accountId("https://steamcommunity.com/id/someone"))
        assertEquals("Archon 5", Deadlock.rankName(75))
        assertEquals("Eternus 6", Deadlock.rankName(116))
        assertNull(Deadlock.rankName(0))
    }

    @Test
    fun parsesActiveMatchAndProfileLinks() {
        val a = Deadlock.parseActive(
            Json.parseToJsonElement(
                """{"match_id":7,"start_time":100,"match_mode":4,"net_worth_team_0":10,"net_worth_team_1":20,
                   "players":[{"account_id":1,"team":0,"hero_id":5},{"account_id":2,"team":1,"hero_id":6}]}""",
            ),
        )!!
        assertEquals(listOf(2, 3), a.players.map { it.team }, "команды как в трансляции")
        assertEquals(20, a.souls[3])
        assertEquals("https://steamcommunity.com/profiles/76561198703652814", Deadlock.profileUrl(743387086L))
        assertNull(Deadlock.rankImage(0))
    }
}
