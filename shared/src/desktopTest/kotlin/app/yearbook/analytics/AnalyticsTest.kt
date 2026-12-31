package app.yearbook.analytics

import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.core.Ids
import app.yearbook.core.Period
import app.yearbook.funfacts.FunFactsEngine
import app.yearbook.funfacts.Metrics
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnalyticsTest {

    private val msk = 180
    private val h = Calendar.HOUR_MS
    private fun at(y: Int, m: Int, d: Int, hour: Int) = Calendar.startOfDayUtc(CivilDate(y, m, d), msk) + hour * h

    private val sql = JdbcSqlPort.withSchema()
    private val writer = SyncWriter(sql, DeviceIdentity.load(sql) { 0L }) { 0L }

    private fun game(id: String, title: String, mergedInto: String? = null) = writer.write {
        upsert("game", mapOf("id" to id, "title" to title, "normalized_title" to title.lowercase(), "platform" to "PC", "merged_into_id" to mergedInto))
    }

    private fun gameSession(gameId: String, source: String, start: Long, end: Long, active: Long? = null) = writer.write {
        upsert(
            "activity_session",
            mapOf(
                "id" to Ids.v7(start), "kind" to "GAME", "source" to source, "game_id" to gameId,
                "started_at" to start, "ended_at" to end, "utc_offset_min" to msk.toLong(), "active_ms" to active,
            ),
        )
    }

    @Test
    fun calendarRoundTripsAndKnowsWeekdays() {
        for (day in listOf(-1000L, 0L, 19_000L, 20_430L, 60_000L)) assertEquals(day, Calendar.fromEpochDay(day).epochDay)
        assertEquals(CivilDate(2026, 12, 8), Calendar.fromEpochDay(CivilDate(2026, 12, 8).epochDay))
        assertEquals(1, CivilDate(2026, 12, 8).dayOfWeek) // вторник
        assertEquals(29, Calendar.daysInMonth(2024, 2))
        assertEquals(28, Calendar.daysInMonth(2026, 2))
    }

    @Test
    fun unionMergesOverlappingSourcesWithoutDoubleCounting() {
        val u = Intervals.union(listOf(Interval(0, 10), Interval(5, 20), Interval(20, 25), Interval(30, 40)))
        assertEquals(listOf(Interval(0, 25), Interval(30, 40)), u)
        assertEquals(35, Intervals.total(u))
        assertEquals(8, Intervals.overlap(u, Intervals.union(listOf(Interval(22, 35)))))
    }

    @Test
    fun heatmapUsesLocalTimeAndSplitsAcrossHours() {
        // 2026-12-07 (понедельник) 23:30–00:30 по Москве.
        val start = at(2026, 12, 7, 23) + 30 * 60_000
        val grid = Intervals.heatmap(listOf(Interval(start, start + h, msk)))
        assertEquals(30 * 60_000L, grid[0][23])
        assertEquals(30 * 60_000L, grid[1][0])
    }

    @Test
    fun processAndSteamSessionsOfSameGameAreDeduplicated() {
        val genshin = Ids.gameByTitle("PC", "genshin impact")
        val genshinIgdb = Ids.gameByIgdb(119277)
        game(genshinIgdb, "Genshin Impact")
        game(genshin, "Genshin Impact", mergedInto = genshinIgdb)
        game(Ids.gameBySteam(570), "Dota 2")
        // Процесс-детектор на ПК и тот же отрезок, увиденный через merged-дубль на ноутбуке.
        gameSession(genshin, "PROCESS", at(2026, 3, 1, 20), at(2026, 3, 1, 22), active = 90 * 60_000L)
        gameSession(genshinIgdb, "PROCESS", at(2026, 3, 1, 21), at(2026, 3, 1, 23))
        gameSession(Ids.gameBySteam(570), "STEAM_PRESENCE", at(2026, 3, 2, 18), at(2026, 3, 2, 19))
        gameSession(Ids.gameBySteam(570), "PROCESS", at(2026, 3, 2, 18), at(2026, 3, 2, 19))

        val data = AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.load(Period.year(2026, msk))
        val stats = StatsCalculator.compute(data)
        assertEquals(listOf("Genshin Impact", "Dota 2"), stats.topGames.map { it.name })
        assertEquals(3 * h, stats.topGames[0].valueMs)
        assertEquals(1 * h, stats.topGames[1].valueMs)
        assertEquals(4 * h, stats.gamesTotalMs)
        assertEquals(CivilDate(2026, 3, 1), stats.peakDay!!.first)
        assertEquals(202603, stats.peakMonth!!.first)
    }

    @Test
    fun allTimeGamesUnionSourcesInsteadOfSummingThem() {
        val dota = Ids.gameBySteam(570)
        val elden = Ids.gameBySteam(1245620)
        game(dota, "Dota 2")
        game(elden, "Elden Ring")
        // Один и тот же вечер: процесс-детектор и Steam presence. Раньше «за всё время» показывало 4 часа вместо 2.
        gameSession(dota, "PROCESS", at(2026, 3, 2, 18), at(2026, 3, 2, 20))
        gameSession(dota, "STEAM_PRESENCE", at(2026, 3, 2, 18) + 60_000, at(2026, 3, 2, 20))
        gameSession(elden, "PROCESS", at(2026, 4, 1, 18), at(2026, 4, 1, 19))
        writer.write {
            upsert("integration_account", mapOf("id" to "steam", "provider" to "STEAM", "external_user_id" to "1", "display_name" to "me"))
            // Steam знает и время до Yearbook: у Elden Ring его больше, чем своих сессий.
            for ((day, min) in listOf("2026-04-01" to 240L, "2026-04-02" to 300L)) upsert(
                "steam_playtime_snapshot",
                mapOf(
                    "id" to "snap-$day", "account_id" to "steam", "app_id" to 1245620L, "game_id" to elden,
                    "local_date" to day, "playtime_forever_min" to min, "captured_at" to 0L,
                ),
            )
        }

        val all = AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.allTimeGames().associateBy { it.name }
        assertEquals(2 * h, all.getValue("Dota 2").valueMs)
        assertEquals(1, all.getValue("Dota 2").count)
        assertEquals(5 * h, all.getValue("Elden Ring").valueMs)
        assertEquals(1, StatsCalculator.compute(AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.load(Period.year(2026, msk)))
            .topGames.single { it.name == "Dota 2" }.count)
    }

    @Test
    fun openSessionsDoNotGrowForever() {
        val dota = Ids.gameBySteam(570)
        val elden = Ids.gameBySteam(1245620)
        game(dota, "Dota 2")
        game(elden, "Elden Ring")
        fun open(id: String, gameId: String, start: Long) = writer.write {
            upsert(
                "activity_session",
                mapOf("id" to id, "kind" to "GAME", "source" to "PROCESS", "game_id" to gameId, "started_at" to start, "utc_offset_min" to msk.toLong()),
            )
        }
        val now = at(2026, 3, 10, 12)
        // С другого устройства, которое так и не закрыло сессию: пульса здесь нет — не больше 12 часов.
        open("foreign", dota, at(2026, 3, 1, 20))
        // Своя, но коллектор упал час спустя: до последнего пульса плюс запас.
        open("mine", elden, at(2026, 3, 9, 20))
        sql.execute("INSERT INTO session_heartbeat(session_id, last_seen_at, active_ms) VALUES (?, ?, 0)", listOf("mine", at(2026, 3, 9, 21)))

        val repo = AnalyticsRepository(sql) { now }
        val all = repo.allTimeGames().associateBy { it.name }
        assertEquals(OpenSessions.MAX_FOREIGN_MS, all.getValue("Dota 2").valueMs)
        assertEquals(h + OpenSessions.HEARTBEAT_SLACK_MS, all.getValue("Elden Ring").valueMs)
        val stats = StatsCalculator.compute(repo.load(Period.year(2026, msk)))
        assertEquals(OpenSessions.MAX_FOREIGN_MS + h + OpenSessions.HEARTBEAT_SLACK_MS, stats.gamesTotalMs)

        // Живой коллектор: пульс свежий — сессия идёт «до сейчас».
        sql.execute("UPDATE session_heartbeat SET last_seen_at = ? WHERE session_id = 'mine'", listOf(now - 10_000))
        assertEquals(now - at(2026, 3, 9, 20), repo.allTimeGames().single { it.name == "Elden Ring" }.valueMs)
    }

    @Test
    fun musicDuringGameBecomesSoundtrack() {
        val gid = Ids.gameBySteam(1245620)
        game(gid, "Elden Ring")
        gameSession(gid, "PROCESS", at(2026, 5, 1, 20), at(2026, 5, 1, 22))
        writer.write {
            upsert("artist", mapOf("id" to "a1", "spotify_id" to "s-a1", "name" to "Artist One"))
            upsert("genre", mapOf("id" to "g1", "domain" to "MUSIC", "name" to "post-rock"))
            upsert("artist_genre", mapOf("id" to "ag1", "artist_id" to "a1", "genre_id" to "g1"))
            upsert("track", mapOf("id" to "t1", "spotify_id" to "s-t1", "name" to "Track", "duration_ms" to 30 * 60_000L))
            upsert("track_artist", mapOf("id" to "ta1", "track_id" to "t1", "artist_id" to "a1", "position" to 0L))
            upsert("integration_account", mapOf("id" to "acc", "provider" to "SPOTIFY", "external_user_id" to "me", "display_name" to "me"))
            for (i in 0 until 6) {
                val start = at(2026, 5, 1, 19) + i * 30 * 60_000L
                upsert(
                    "spotify_play",
                    mapOf(
                        "id" to "p$i", "account_id" to "acc", "track_id" to "t1", "started_at" to start,
                        "played_at" to start, "ms_played" to 30 * 60_000L, "utc_offset_min" to msk.toLong(),
                        "source" to "RECENTLY_PLAYED",
                    ),
                )
            }
        }
        val stats = StatsCalculator.compute(AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.load(Period.year(2026, msk)))
        val st = stats.soundtracks.single()
        assertEquals("Elden Ring", st.title)
        assertEquals(2 * h, st.overlapMs)
        assertEquals("Artist One", st.artists.single().name)
        assertEquals("post-rock", st.genres.single().name)
        assertEquals(3 * h, stats.musicTotalMs)
        // Музыка на фоне игры не удваивает общее время: 19:00–22:00 = 3 часа.
        assertEquals(3 * h, stats.totalTrackedMs)
    }

    @Test
    fun malObservationsBecomeDeltasAndSteamGapIsUnattributed() {
        writer.write {
            upsert("integration_account", mapOf("id" to "mal", "provider" to "MAL", "external_user_id" to "me", "display_name" to "me"))
            upsert("mal_media", mapOf("id" to "m1", "kind" to "ANIME", "mal_id" to 1L, "title" to "Frieren", "average_episode_sec" to 1440L))
            var t = at(2026, 1, 10, 12)
            for ((i, ep) in listOf(0L, 3L, 7L).withIndex()) {
                upsert(
                    "mal_progress_observation",
                    mapOf(
                        "id" to "o$i", "account_id" to "mal", "media_id" to "m1", "mal_updated_at" to t, "utc_offset_min" to msk.toLong(),
                        "status" to "WATCHING", "score" to 0L, "progress_episodes" to ep, "progress_chapters" to 0L, "progress_volumes" to 0L,
                    ),
                )
                t += 24 * h
            }
            upsert("integration_account", mapOf("id" to "st", "provider" to "STEAM", "external_user_id" to "7656", "display_name" to "me"))
            upsert("game", mapOf("id" to "dota", "title" to "Dota 2", "normalized_title" to "dota 2", "platform" to "PC"))
            for ((d, min) in listOf("2026-02-01" to 100L, "2026-02-02" to 220L)) {
                upsert(
                    "steam_playtime_snapshot",
                    mapOf("id" to d, "account_id" to "st", "app_id" to 570L, "game_id" to "dota", "local_date" to d, "playtime_forever_min" to min, "captured_at" to 0L),
                )
            }
        }
        gameSession("dota", "PROCESS", at(2026, 2, 2, 10), at(2026, 2, 2, 11))
        val stats = StatsCalculator.compute(AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.load(Period.year(2026, msk)))
        assertEquals(7, stats.animeEpisodes)
        assertEquals(7 * 24 * 60_000L, stats.animeEstimatedMs)
        assertEquals((120 - 60) * 60_000L, stats.unattributedSteamMs)
    }

    @Test
    fun streaksCountConsecutiveLocalDays() {
        val s = StatsCalculator.streakOf("h", "Чтение", setOf(10L, 11L, 12L, 20L, 21L), todayEpochDay = 22)
        assertEquals(3, s.longestDays)
        assertEquals(2, s.currentDays)
        assertEquals(5, s.activeDays)
    }

    @Test
    fun funFactsRenderWithThresholdsAndOverrides() {
        val engine = FunFactsEngine.load(
            """{"facts":[{"id":"moon_flight","formula":"games.hours / 10","template":{"ru":"Тест {value|round1} / {games.hours|int} ч"}}]}""",
        )
        val facts = engine.evaluate(mapOf("games.hours" to 1234.0, "total.hours" to 2000.0, "music.hours" to 0.0))
        val moon = facts.first { it.id == "moon_flight" }
        assertEquals("Тест 123,4 / 1 234 ч", moon.text)
        assertTrue(facts.none { it.id == "war_and_peace" }, "Факт ниже порога не показывается")
        assertTrue(facts.any { it.id == "working_weeks" })
    }

    @Test
    fun wrappedHasIntroOutroAndFacts() {
        val gid = Ids.gameBySteam(1)
        game(gid, "Game")
        gameSession(gid, "PROCESS", at(2026, 7, 1, 10), at(2026, 7, 5, 10)) // 96 ч: факты проходят пороги
        val stats = StatsCalculator.compute(AnalyticsRepository(sql) { at(2026, 12, 31, 0) }.load(Period.year(2026, msk)))
        val facts = FunFactsEngine.load(null).evaluate(Metrics.from(stats))
        val cards = WrappedBuilder.build("2026", stats, facts)
        assertTrue(cards.first() is StoryCard.Intro)
        assertTrue(cards.last() is StoryCard.Outro)
        assertTrue(cards.any { it is StoryCard.TopList && it.domain == StoryCard.Domain.GAMES })
        assertTrue(cards.any { it is StoryCard.Fact })
    }
}
