package app.yearbook.social

import app.yearbook.Settings
import app.yearbook.account.AccountService
import app.yearbook.auth.CredentialVault
import app.yearbook.domain.ActivityCategory
import app.yearbook.testing.JdbcSqlPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SocialClientTest {

    private fun period(label: String, games: List<ProfileItem>) = ProfilePeriod(
        label, totalMs = 10 * 3_600_000L, activeDays = 5,
        byCategory = mapOf(ActivityCategory.GAMES to 7 * 3_600_000L, ActivityCategory.MUSIC to 3 * 3_600_000L),
        games = games, artists = listOf(ProfileItem("МУККА", 3_600_000L, 40)), tracks = emptyList(),
        anime = listOf(ProfileItem("Frieren", 7_200_000L, 12, "https://cdn.example/f.jpg")), manga = emptyList(), watched = emptyList(),
        plays = 40, animeEpisodes = 12, mangaChapters = 0,
    )

    @Test
    fun profileRoundTripsAndFindsCommonItems() {
        val p = SharedProfile(
            "alice", 123L,
            mapOf(SharedProfile.YEAR to period("2026 год", listOf(ProfileItem("Deadlock", 5_000_000L), ProfileItem("Hades II", 1_000L)))),
            listOf(ProfileItem("Dota 2", 9_000_000L, 3)),
        )
        val back = SharedProfile.parse(p.toJson())
        assertEquals(p, back, "профиль переживает JSON без потерь")
        val common = commonItems(listOf(ProfileItem("deadlock", 1L), ProfileItem("Elden Ring", 2L)), back.periods.getValue(SharedProfile.YEAR).games)
        assertEquals(listOf(CommonItem("deadlock", 1L, 5_000_000L)), common, "общее ищется без учёта регистра")
    }

    private class MemoryVault : CredentialVault {
        private val m = mutableMapOf<String, ByteArray>()
        override fun load(key: String) = m[key]
        override fun save(key: String, value: ByteArray) { m[key] = value }
        override fun delete(key: String) { m.remove(key) }
    }

    @Test
    fun loginErrorsSayWhatToCheck() = runBlocking {
        val http = app.yearbook.net.Http.client()
        val acc = AccountService(http, Settings(JdbcSqlPort.withSchema()), MemoryVault()) { "dev" }
        suspend fun failure(server: String) = runCatching { acc.register(server, "nick", "password-1") }.exceptionOrNull()?.message.orEmpty()

        val closed = java.net.ServerSocket(0).use { it.localPort }
        assertTrue("не отвечает" in failure("http://127.0.0.1:$closed"), "закрытый порт")

        // На порту отвечает роутер или чужой сайт — и с 200, и с ошибкой.
        for (status in listOf(200, 404)) {
            val web = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
            web.createContext("/") { e -> val b = "<html>router</html>".toByteArray(); e.sendResponseHeaders(status, b.size.toLong()); e.responseBody.use { it.write(b) } }
            web.start()
            val text = failure("http://127.0.0.1:${web.address.port}")
            web.stop(0)
            assertTrue(if (status == 200) "не сервер Yearbook" in text else "404" in text && "<" !in text, text)
        }
        assertTrue(!acc.loggedIn, "ошибка не оставляет устройство «вошедшим»")
        http.close()
    }

    /**
     * Сквозная проверка клиента против настоящего сервера. Запуск:
     * YEARBOOK_E2E_SERVER=http://127.0.0.1:8090 ./gradlew :shared:desktopTest --tests '*SocialClientTest*'
     */
    @Test
    fun endToEndAgainstRunningServer() = runBlocking {
        val server = System.getenv("YEARBOOK_E2E_SERVER") ?: return@runBlocking
        val http = HttpClient(OkHttp)
        fun client(): Pair<AccountService, SocialService> {
            val sql = JdbcSqlPort.withSchema()
            val device = "dev-" + Random.nextInt(1_000_000)
            val acc = AccountService(http, Settings(sql), MemoryVault()) { device }
            return acc to SocialService(acc)
        }
        val tag = Random.nextInt(100_000, 999_999)
        val (aAcc, a) = client()
        val (bAcc, b) = client()
        aAcc.register(server, "e2e_a$tag", "password-a-$tag")
        bAcc.register(server, "e2e_b$tag", "password-b-$tag")

        assertEquals(FriendStatus.OUTGOING, a.add("E2E_B$tag"))
        assertEquals(listOf(FriendStatus.INCOMING), b.friends().map { it.status })
        b.accept("e2e_a$tag")
        assertEquals(listOf(FriendStatus.FRIEND), a.friends().map { it.status })

        val profile = SharedProfile("e2e_b$tag", 1L, mapOf(SharedProfile.YEAR to period("2026 год", listOf(ProfileItem("Deadlock", 1L)))), emptyList())
        b.publish(profile)
        val seen = a.profile("e2e_b$tag")
        assertEquals(profile.periods, seen.periods)
        assertTrue(a.friends().single().profileUpdatedAt != null)

        // «Сейчас»: виден другу, пока не убрали.
        b.putNow(NowState(NowItem("Deadlock", ref = "steam:1422450", elapsedMs = 60_000), NowItem("Песня \"в кавычках\"", "МУККА")))
        val live = a.friendsNow().single()
        assertEquals("e2e_b$tag", live.nick)
        assertEquals("Песня \"в кавычках\"", live.state.music!!.name)
        assertTrue(live.state.game!!.elapsedMs in 60_000..70_000)
        b.putNow(null)
        assertEquals(emptyList(), a.friendsNow())

        // Вход с другого «устройства» по тому же паролю видит тех же друзей.
        val (cAcc, c) = client()
        cAcc.login(server, "e2e_a$tag", "password-a-$tag")
        assertEquals(listOf("e2e_b$tag"), c.friends().map { it.nick })

        // Ключи сервисов через настоящий сервер.
        val relay = app.yearbook.sync.RelayConfig(server, ByteArray(32) { 5 })
        fun keys(acc: AccountService): Pair<MemoryVault, app.yearbook.account.ConnectionSync> {
            val sql = JdbcSqlPort.withSchema(); val v = MemoryVault()
            return v to app.yearbook.account.ConnectionSync(acc, { relay }, v, Settings(sql), sql, System::currentTimeMillis) { null }
        }
        val (v1, k1) = keys(aAcc); val (v2, k2) = keys(cAcc)
        v1.save("tmdb.apiKey", "e2e-key".encodeToByteArray())
        assertEquals(setOf("TMDB"), k1.sync().sent)
        assertEquals(setOf("TMDB"), k2.sync().received)
        assertEquals("e2e-key", v2.load("tmdb.apiKey")?.decodeToString())

        a.remove("e2e_b$tag")
        assertTrue(runCatching { a.profile("e2e_b$tag") }.isFailure, "после удаления профиль закрыт")
        b.unpublish()
        http.close()
    }
}

class SocialCompareTest {
    private fun p(games: List<ProfileItem>, hours: List<Long> = List(24) { 0L }) = ProfilePeriod(
        "x", 0, 0, emptyMap(), games, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, 0, hours = hours,
    )

    @Test
    fun tasteMatchStreakPeakAndSuggestions() {
        val a = listOf(ProfileItem("Deadlock", 60), ProfileItem("Hades", 40))
        val b = listOf(ProfileItem("deadlock", 30), ProfileItem("Dota 2", 70))
        assertEquals(0.3, tasteMatch(a, b)!!, 1e-9, "общее — минимум долей: min(0.6, 0.3)")
        assertEquals(1.0, tasteMatch(a, a)!!, 1e-9)
        assertEquals(null, tasteMatch(a, emptyList()))
        assertEquals(listOf("Dota 2"), suggestions(a, b).map { it.name })
        assertEquals(3, ProfilePeriod.longestStreak(mapOf(1L to 5L, 2L to 5L, 3L to 5L, 5L to 1L, 6L to 0L, 7L to 3L)))
        assertEquals(22, peakHour(List(24) { if (it == 22) 9L else 1L }))
        val m = tasteMatch(p(a), p(b))
        assertEquals(listOf("Игры"), m.byTopic.map { it.first })
        val back = SharedProfile.parse(SharedProfile("n", 1, mapOf("year" to p(a, List(24) { it.toLong() }).copy(months = mapOf(202601 to 5L), longestStreak = 4)), emptyList()).toJson())
        assertEquals(4, back.periods.getValue("year").longestStreak)
        assertEquals(mapOf(202601 to 5L), back.periods.getValue("year").months)
        assertEquals(23L, back.periods.getValue("year").hours[23])
    }
}

class SocialGroupTest {
    private fun p(total: Long, games: List<ProfileItem>) = ProfilePeriod(
        "x", total, 1, emptyMap(), games, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, 0,
    )

    @Test
    fun groupMatrixAndFriendStories() {
        val dl = ProfileItem("Deadlock", 10, ref = "steam:1422450")
        val profiles = linkedMapOf(
            "Вы" to p(100, listOf(dl, ProfileItem("Hades", 5))),
            "kira" to p(300, listOf(ProfileItem("deadlock", 20), ProfileItem("Hades", 1))),
            "max" to p(50, listOf(ProfileItem("Deadlock", 7), ProfileItem("Dota 2", 9))),
        )
        val g = groupCommon(profiles) { it.games }
        assertEquals("Deadlock", g.first().name)
        assertEquals(3, g.first().byUser.size)
        assertEquals("steam:1422450", g.first().ref, "ссылка берётся у того, у кого она есть")
        assertEquals(listOf("Deadlock", "Hades"), g.map { it.name })
        assertEquals(3, matchMatrix(profiles).size)

        val cards = app.yearbook.analytics.friendStories("Вы", profiles)
        val rank = cards.filterIsInstance<app.yearbook.analytics.StoryCard.FriendsRank>().single()
        assertEquals(2, rank.place)
        assertEquals("kira", cards.filterIsInstance<app.yearbook.analytics.StoryCard.FriendsMatch>().single().nick)
        assertEquals("Deadlock", cards.filterIsInstance<app.yearbook.analytics.StoryCard.FriendsShared>().single().name)
        assertTrue(app.yearbook.analytics.friendStories("Вы", mapOf("Вы" to profiles.getValue("Вы"))).isEmpty())
    }
}
