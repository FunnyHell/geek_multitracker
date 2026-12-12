package app.yearbook.social

import app.yearbook.AppGraph
import app.yearbook.DeviceProfile
import app.yearbook.Settings
import app.yearbook.SystemClock
import app.yearbook.account.AccountService
import app.yearbook.analytics.StatsCalculator
import app.yearbook.auth.CredentialVault
import app.yearbook.core.Calendar
import app.yearbook.core.Period
import app.yearbook.db.DriverFactory
import app.yearbook.domain.ActivityCategory
import app.yearbook.testing.JdbcSqlPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.random.Random
import kotlin.test.Test

/**
 * Демо друзей на локальном сервере. Не тест: запускается, только если заданы переменные.
 *
 *   YEARBOOK_DEMO_SERVER=http://127.0.0.1:8091 YEARBOOK_DEMO_DIR=<папка YEARBOOK_DATA_DIR демо-копии> \
 *   ./gradlew :shared:desktopTest --tests '*DemoSeed*' --rerun
 *
 * Демон демо-копии должен работать (токен аккаунта сохраняется через его хранилище секретов).
 * Заводит: `demo` (вход в демо-копии, пароль demo-demo-demo), друзей kira и max_ow с профилями,
 * входящую заявку от lena и исходящую к oleg.
 */
class DemoSeed {

    /** Хранилище секретов демо-демона через его локальный API (порт и токен — в daemon.lock). */
    private class DaemonVault(dir: File) : CredentialVault {
        private val http = java.net.http.HttpClient.newHttpClient()
        private val lock = File(dir, "daemon.lock").readText().trim().split(' ')
        private fun req(method: String, key: String, body: ByteArray? = null): HttpResponse<ByteArray> = http.send(
            HttpRequest.newBuilder(URI("http://127.0.0.1:${lock[1]}/vault/${URLEncoder.encode(key, Charsets.UTF_8)}"))
                .header("X-Yearbook-Token", lock[2])
                .method(method, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody()).build(),
            HttpResponse.BodyHandlers.ofByteArray(),
        )
        override fun load(key: String) = req("GET", key).let { if (it.statusCode() == 200) it.body() else null }
        override fun save(key: String, value: ByteArray) { check(req("PUT", key, value).statusCode() in 200..299) }
        override fun delete(key: String) { req("DELETE", key) }
    }

    private class MemoryVault : CredentialVault {
        private val m = mutableMapOf<String, ByteArray>()
        override fun load(key: String) = m[key]
        override fun save(key: String, value: ByteArray) { m[key] = value }
        override fun delete(key: String) { m.remove(key) }
    }

    private val rnd = Random(2026)
    private fun h(x: Double) = (x * 3_600_000).toLong()
    private fun List<ProfileItem>.scaled(k: Double) = map { it.copy(ms = (it.ms * k).toLong()) }
    private fun items(vararg p: Pair<String, Double>) = p.map { (n, hours) -> ProfileItem(n, h(hours)) }

    /** Профиль друга: часть ваших топов (с другим временем) плюс своё; распорядок сдвинут на [shift] часов. */
    private fun friendPeriod(
        mine: ProfilePeriod, label: String, scale: Double, keepGames: Int, ownGames: List<ProfileItem>, keepArtists: Int,
        ownArtists: List<ProfileItem>, anime: List<ProfileItem>, watched: List<ProfileItem>, manga: List<ProfileItem>,
        gameGenres: List<ProfileItem>, musicGenres: List<ProfileItem>, animeGenres: List<ProfileItem>, shift: Int,
        musicBias: Double,
    ): ProfilePeriod {
        fun mix(keep: List<ProfileItem>, own: List<ProfileItem>) =
            (keep.map { it.copy(ms = (it.ms * scale * (0.4 + rnd.nextDouble())).toLong()) } + own.map { it.copy(ms = (it.ms * scale).toLong()) })
                .sortedByDescending { it.ms }
        val games = mix(mine.games.take(keepGames), ownGames)
        val artists = mix(mine.artists.take(keepArtists), ownArtists)
        val an = anime.map { it.copy(ms = (it.ms * scale).toLong(), count = (it.ms * scale / 1_440_000).toInt()) }
        val gamesMs = games.sumOf { it.ms }
        val musicMs = (artists.sumOf { it.ms } * musicBias).toLong()
        val animeMs = an.sumOf { it.ms }
        val moviesMs = (watched.sumOf { it.ms } * scale).toLong()
        val mangaMs = (manga.sumOf { it.ms } * scale).toLong()
        val total = (gamesMs + animeMs + moviesMs + mangaMs + musicMs * 0.35).toLong()
        val hours = List(24) { i -> mine.hours.getOrElse(Math.floorMod(i - shift, 24)) { 0L }.let { (it * scale * (0.7 + rnd.nextDouble() * 0.6)).toLong() } }
            .let { l -> if (l.all { it == 0L }) List(24) { i -> h(if (i in (18 + shift)..(23 + shift)) 9.0 else 1.5) } else l }
        val months = (mine.months.ifEmpty { (1..12).associate { 2026_00 + it to h(40.0) } }).mapValues { (_, v) -> (v * scale * (0.5 + rnd.nextDouble())).toLong() }
        return ProfilePeriod(
            label = label, totalMs = total, activeDays = (mine.activeDays * (0.7 + rnd.nextDouble() * 0.5)).toInt().coerceAtLeast(3),
            byCategory = mapOf(
                ActivityCategory.GAMES to gamesMs, ActivityCategory.MUSIC to musicMs, ActivityCategory.ANIME to animeMs,
                ActivityCategory.MOVIES to moviesMs, ActivityCategory.MANGA to mangaMs,
            ).filterValues { it > 0 },
            games = games, artists = artists, tracks = emptyList(), anime = an, manga = manga, watched = watched,
            plays = (musicMs / 200_000).toInt(), animeEpisodes = an.sumOf { it.count }, mangaChapters = (mangaMs / 300_000).toInt(),
            gameGenres = gameGenres.scaled(scale), musicGenres = musicGenres.scaled(scale), animeGenres = animeGenres.scaled(scale),
            hours = hours, weekdays = List(7) { d -> h((if (d >= 5) 30.0 else 14.0) * scale * (0.7 + rnd.nextDouble() * 0.6)) },
            months = months, longestStreak = (mine.longestStreak * (0.6 + rnd.nextDouble())).toInt().coerceAtLeast(4),
            peakDayMs = h(6.0 + rnd.nextDouble() * 6),
        )
    }

    @Test
    fun seed() = runBlocking {
        val server = System.getenv("YEARBOOK_DEMO_SERVER") ?: return@runBlocking
        val dir = File(System.getenv("YEARBOOK_DEMO_DIR") ?: return@runBlocking)
        val http = HttpClient(OkHttp)

        // 1) Демо-копия приложения входит как demo и делится профилем.
        val graph = AppGraph(DriverFactory(dir).createDriver(), SystemClock, DaemonVault(dir), DeviceProfile("Демо", "Windows", "desktop", 10), { "" })
        val me = graph.account
        val pw = "demo-demo-demo"
        runCatching { me.register(server, "demo", pw) }.onFailure { me.login(server, "demo", pw) }
        graph.settings[SocialService.SHARE] = "1"
        val social = graph.social

        // 2) Своя статистика — от неё строятся профили друзей, чтобы было что сравнивать.
        val now = SystemClock.nowMs()
        val off = SystemClock.utcOffsetMinutes(now)
        val today = Calendar.localDate(now, off)
        fun period(p: Period, label: String) = ProfilePeriod.from(label, StatsCalculator.compute(graph.analytics.load(p), Calendar.localDate(now, off).epochDay))
        val myYear = period(Period.year(today.year, off), "${today.year} год")
        val myMonth = period(Period.month(today.year, today.month, off), "Месяц")
        println("demo: год ${myYear.totalMs / 3_600_000} ч, игр в топе ${myYear.games.size}, артистов ${myYear.artists.size}")

        // 3) Друзья.
        suspend fun friend(nick: String): SocialService {
            val acc = AccountService(http, Settings(JdbcSqlPort.withSchema()), MemoryVault()) { "seed-$nick" }
            runCatching { acc.register(server, nick, "$nick-password") }.onFailure { acc.login(server, nick, "$nick-password") }
            return SocialService(acc)
        }
        fun profile(nick: String, build: (ProfilePeriod, String, Double) -> ProfilePeriod) = SharedProfile(
            nick, now,
            mapOf(SharedProfile.YEAR to build(myYear, "${today.year} год", 1.0), SharedProfile.MONTH to build(myMonth, "Месяц", 1.0 / 9)),
            build(myYear, "", 2.2).games.take(12),
        )

        val kira = friend("kira")
        kira.publish(profile("kira") { mine, label, k ->
            friendPeriod(
                mine, label, 1.25 * k, keepGames = 3,
                ownGames = items("Baldur's Gate 3" to 140.0, "Hollow Knight: Silksong" to 62.0, "Hades II" to 48.0, "Counter-Strike 2" to 35.0),
                keepArtists = 4, ownArtists = items("Arctic Monkeys" to 30.0, "Daft Punk" to 22.0, "Radiohead" to 15.0),
                anime = items("Sousou no Frieren" to 20.0, "Dandadan" to 9.0, "Solo Leveling" to 7.0),
                watched = items("Arcane" to 14.0, "Severance" to 9.0, "Дюна: Часть вторая" to 2.8),
                manga = items("Berserk" to 11.0),
                gameGenres = items("RPG" to 210.0, "Action" to 160.0, "Indie" to 90.0, "Shooter" to 35.0),
                musicGenres = items("rock" to 40.0, "indie rock" to 25.0, "electronic" to 22.0),
                animeGenres = items("Fantasy" to 25.0, "Action" to 16.0, "Adventure" to 9.0), shift = 2, musicBias = 1.0,
            )
        })
        val max = friend("max_ow")
        max.publish(profile("max_ow") { mine, label, k ->
            friendPeriod(
                mine, label, 0.8 * k, keepGames = 1,
                ownGames = items("Stardew Valley" to 55.0, "Genshin Impact" to 80.0, "Honkai: Star Rail" to 45.0),
                keepArtists = 1, ownArtists = items("Hans Zimmer" to 40.0, "Joe Hisaishi" to 35.0, "Yoko Kanno" to 28.0, "Kino" to 20.0, "Мукка" to 12.0),
                anime = items("Kusuriya no Hitorigoto" to 30.0, "Bocchi the Rock!" to 16.0, "Chainsaw Man" to 12.0, "Sousou no Frieren" to 10.0),
                watched = items("The Bear" to 12.0, "Shogun" to 10.0),
                manga = items("Vagabond" to 18.0, "One Piece" to 25.0),
                gameGenres = items("RPG" to 90.0, "Simulation" to 55.0, "Adventure" to 50.0),
                musicGenres = items("soundtrack" to 90.0, "jazz" to 30.0, "post-punk" to 20.0),
                animeGenres = items("Drama" to 30.0, "Comedy" to 22.0, "Mystery" to 20.0), shift = -9, musicBias = 2.5,
            )
        })
        val lena = friend("lena")
        lena.publish(profile("lena") { mine, label, k ->
            friendPeriod(
                mine, label, 0.6 * k, keepGames = 2, ownGames = items("The Sims 4" to 60.0), keepArtists = 2, ownArtists = items("Imagine Dragons" to 20.0),
                anime = items("Spy x Family" to 10.0), watched = items("Уэнсдей" to 8.0), manga = emptyList(),
                gameGenres = items("Simulation" to 60.0), musicGenres = items("pop" to 30.0), animeGenres = items("Comedy" to 10.0), shift = -4, musicBias = 1.2,
            )
        })
        friend("oleg")

        // 4) Связи: kira и max — друзья, lena зовёт demo, demo зовёт oleg.
        for ((nick, svc) in listOf("kira" to kira, "max_ow" to max)) {
            runCatching { social.add(nick) }
            runCatching { svc.accept("demo") }
        }
        runCatching { lena.add("demo") }
        runCatching { social.add("oleg") }
        println("demo: " + social.friends().joinToString { "${it.nick}=${it.status}" })
        http.close()
    }
}
