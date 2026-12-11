package app.yearbook.collector.deadlock

import app.yearbook.collector.metadata.MetaCache
import app.yearbook.core.Calendar
import app.yearbook.net.double
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlin.math.max

/** [card] — вертикальный портрет героя. Имена — английские, как их называют игроки. */
data class DlHero(val id: Int, val name: String, val icon: String?, val card: String? = null)

/** Найденный по нику игрок. */
data class DlPlayer(val accountId: Long, val name: String, val avatar: String?, val recentMatches: Int)

/** Матч, который идёт прямо сейчас (вкладка «Наблюдать» в игре). Команды приведены к номерам трансляции: 2 и 3. */
data class ActiveMatch(val matchId: Long, val startS: Long, val ranked: Boolean, val souls: Map<Int, Int>, val players: List<LivePlayer>)

data class DlMatch(
    val id: Long, val heroId: Int, val startS: Long, val durationS: Int, val win: Boolean, val ranked: Boolean,
    val kills: Int, val deaths: Int, val assists: Int, val netWorth: Int, val lastHits: Int, val denies: Int,
    val level: Int, val badge: Int?, val abandoned: Boolean,
) {
    val kda: Double get() = (kills + assists).toDouble() / max(1, deaths)
    val soulsPerMin: Double get() = netWorth * 60.0 / max(60, durationS)
}

/** Расширенные показатели героя — их API считает по матчам с полной статистикой (не по всем). */
data class HeroDetail(
    val damagePerMin: Double, val damageTakenPerMin: Double, val objDamagePerMin: Double, val healingMitigatedPerMin: Double,
    val accuracy: Double, val critRate: Double, val lastHitsPerMin: Double, val deniesPerMatch: Double, val mvpRated: Int, val mvp: Int,
)

data class HeroLine(
    val heroId: Int, val hero: DlHero?, val matches: Int, val wins: Int, val kills: Int, val deaths: Int, val assists: Int,
    val timeS: Long, val soulsPerMin: Double, val lastPlayedS: Long, val detail: HeroDetail?,
) {
    val winrate: Double get() = wins.toDouble() / max(1, matches)
    val kda: Double get() = (kills + assists).toDouble() / max(1, deaths)
}

data class PlayerLine(val accountId: Long, val name: String?, val avatar: String?, val matches: Int, val wins: Int) {
    val winrate: Double get() = wins.toDouble() / max(1, matches)
}

data class Bucket(val label: String, val matches: Int, val wins: Int) {
    val winrate: Double get() = wins.toDouble() / max(1, matches)
}

enum class DlPeriod(val title: String, val days: Int?) { WEEK("7 дней", 7), MONTH("30 дней", 30), YEAR("Этот год", null), ALL("Всё время", null) }

enum class DlMode(val title: String) { ALL("Все"), RANKED("Рейтинговые"), UNRANKED("Обычные") }

data class DlReport(
    val accountId: Long, val name: String?, val avatar: String?, val badge: Int?,
    val matches: Int, val wins: Int, val kills: Int, val deaths: Int, val assists: Int, val timeS: Long, val avgDurationS: Int,
    val avgSoulsPerMin: Double, val avgLastHits: Double, val abandons: Int,
    val streakNow: Int, val bestWinStreak: Int, val worstLossStreak: Int,
    val best: DlMatch?, val heroes: List<HeroLine>, val mates: List<PlayerLine>, val party: List<PlayerLine>, val enemies: List<PlayerLine>,
    val recent: List<DlMatch>, val byHour: List<Bucket>, val byWeekday: List<Bucket>, val byMonth: List<Bucket>, val byLength: List<Bucket>,
    val rankHistory: List<Pair<Long, Int>>, val heroesById: Map<Int, DlHero>,
) {
    val winrate: Double get() = wins.toDouble() / max(1, matches)
    val kda: Double get() = (kills + assists).toDouble() / max(1, deaths)
}

/**
 * Статистика Deadlock по открытому API deadlock-api.com (без ключа). Матчи попадают туда, только если профиль Steam
 * открыт или игрока видели в матчах других; у новых аккаунтов история может появиться не сразу.
 */
class Deadlock(private val http: HttpClient, private val cache: MetaCache) {
    private val base = "https://api.deadlock-api.com"

    private suspend fun json(key: String, ttlMs: Long, path: String, vararg params: Pair<String, Any?>): JsonElement? =
        cache.json("deadlock", key, ttlMs) {
            val r = http.get("$base$path") { params.forEach { (k, v) -> if (v != null) parameter(k, v) } }
            if (r.status.value == 404) return@json Json.parseToJsonElement("[]")
            if (r.status.value !in 200..299) error("deadlock-api.com: ${r.status.value}")
            Json.parseToJsonElement(r.bodyAsText())
        }

    suspend fun heroes(): Map<Int, DlHero> = json("heroes|en", MetaCache.WEEK, "/v1/assets/heroes", "language" to "english").list.mapNotNull {
        val id = it["id"].long?.toInt() ?: return@mapNotNull null
        id to DlHero(id, it["name"].str.orEmpty(), it["images"]["icon_image_small"].str ?: it["images"]["icon_image_small_webp"].str, it["images"]["icon_hero_card"].str)
    }.toMap()

    /**
     * Идущие матчи с участием [ids]. Сервис видит только вкладку «Наблюдать» (около 200 матчей),
     * поэтому пустой ответ не значит, что игрок не в матче. Не кэшируется.
     */
    suspend fun active(ids: List<Long>): List<ActiveMatch> {
        if (ids.isEmpty()) return emptyList()
        val r = http.get("$base/v1/matches/active") { parameter("account_ids", ids.distinct().joinToString(",")) }
        if (r.status.value !in 200..299) return emptyList()
        return Json.parseToJsonElement(r.bodyAsText()).list.mapNotNull(::parseActive)
    }

    suspend fun search(query: String): List<DlPlayer> =
        json("search|${query.lowercase()}", MetaCache.DAY, "/v1/players/steam-search", "search_query" to query, "limit" to 10).list.mapNotNull {
            DlPlayer(it["account_id"].long ?: return@mapNotNull null, it["personaname"].str.orEmpty(), it["avatarmedium"].str, it["matches_played_last_30d"].long?.toInt() ?: 0)
        }

    suspend fun matches(accountId: Long, refresh: Boolean = false): List<DlMatch> {
        val ttl = if (refresh) 0L else 10 * 60_000L
        return json("history|$accountId", ttl, "/v1/players/$accountId/match-history").list.mapNotNull { parseMatch(it) }
            .sortedByDescending { it.startS }
    }

    private suspend fun players(accountId: Long, kind: String, fromS: Long?, party: Boolean): List<PlayerLine> {
        val key = "$kind|$accountId|${fromS ?: 0}|$party"
        val path = if (kind == "mate") "/v1/players/$accountId/mate-stats" else "/v1/players/$accountId/enemy-stats"
        return json(key, 30 * 60_000L, path, "min_unix_timestamp" to fromS, "same_party" to (if (party) true else null)).list.mapNotNull {
            val id = (it["mate_id"].long ?: it["enemy_id"].long) ?: return@mapNotNull null
            PlayerLine(id, null, null, it["matches_played"].long?.toInt() ?: 0, it["wins"].long?.toInt() ?: 0)
        }
    }

    private suspend fun heroDetails(accountId: Long, fromS: Long?): Map<Int, HeroDetail> =
        json("herostats|$accountId|${fromS ?: 0}", 30 * 60_000L, "/v1/players/hero-stats", "account_ids" to accountId, "min_unix_timestamp" to fromS)
            .list.mapNotNull {
                val id = it["hero_id"].long?.toInt() ?: return@mapNotNull null
                fun d(k: String) = it[k].double ?: 0.0
                val mvp = it["mvp_rank_counts"].list.mapNotNull { c -> c.long?.toInt() }
                id to HeroDetail(
                    d("damage_per_min"), d("damage_taken_per_min"), d("obj_damage_per_min"), d("damage_mitigated_per_min"),
                    d("accuracy"), d("crit_shot_rate"), d("last_hits_per_min"), d("denies_per_match"),
                    it["mvp_rated_matches"].long?.toInt() ?: 0, mvp.firstOrNull() ?: 0,
                )
            }.toMap()

    /** Имена и аватары Steam пачкой (до 100 за запрос). */
    suspend fun profiles(ids: List<Long>): Map<Long, Pair<String, String?>> {
        if (ids.isEmpty()) return emptyMap()
        return ids.distinct().chunked(100).flatMap { chunk ->
            val sorted = chunk.sorted()
            runCatching {
                json("steam|${sorted.joinToString(",")}", MetaCache.WEEK, "/v1/players/steam", "account_ids" to sorted.joinToString(",")).list
            }.getOrDefault(emptyList()).mapNotNull {
                val id = it["account_id"].long ?: return@mapNotNull null
                id to (it["personaname"].str.orEmpty() to it["avatarmedium"].str)
            }
        }.toMap()
    }

    private suspend fun rank(accountId: Long): Int? =
        runCatching { json("rank|$accountId", 30 * 60_000L, "/v1/players/rank", "account_ids" to accountId).list.firstOrNull()?.get("badge").long?.toInt() }
            .getOrNull()

    /** Для карточки идущего матча: ранги, опыт каждого на его герое, сколько раз вы были с ним в одной команде и против. */
    suspend fun liveExtra(me: Long, players: List<Pair<Long, Int>>, matchId: Long): Map<Long, LiveExtra> = coroutineScope {
        val ids = players.map { it.first }.distinct().sorted().joinToString(",")
        val ranksD = async {
            runCatching {
                json("liverank|$matchId|${players.size}", 60 * 60_000L, "/v1/players/rank", "account_ids" to ids).list
                    .mapNotNull { x -> (x["account_id"].long ?: return@mapNotNull null) to x["badge"].long?.toInt() }.toMap()
            }.getOrDefault(emptyMap())
        }
        val heroD = async {
            runCatching {
                json("livehero|$matchId|${players.size}", 60 * 60_000L, "/v1/players/hero-stats", "account_ids" to ids).list.mapNotNull { x ->
                    val a = x["account_id"].long ?: return@mapNotNull null
                    val h = x["hero_id"].long?.toInt() ?: return@mapNotNull null
                    (a to h) to ((x["matches_played"].long?.toInt() ?: 0) to (x["wins"].long?.toInt() ?: 0))
                }.toMap()
            }.getOrDefault(emptyMap())
        }
        val mates = runCatching { players(me, "mate", null, false) }.getOrDefault(emptyList()).associate { it.accountId to it.matches }
        val enemies = runCatching { players(me, "enemy", null, false) }.getOrDefault(emptyList()).associate { it.accountId to it.matches }
        val ranks = ranksD.await(); val hero = heroD.await()
        players.associate { (id, heroId) ->
            val hs = hero[id to heroId]
            id to LiveExtra(ranks[id], hs?.first ?: 0, hs?.second ?: 0, mates[id] ?: 0, enemies[id] ?: 0)
        }
    }

    suspend fun report(accountId: Long, period: DlPeriod, mode: DlMode, nowMs: Long, offsetMin: Int, refresh: Boolean = false): DlReport = coroutineScope {
        val fromS: Long? = when (period) {
            DlPeriod.ALL -> null
            DlPeriod.YEAR -> Calendar.startOfDayUtc(Calendar.fromEpochDay(Calendar.toEpochDay(Calendar.localDate(nowMs, offsetMin).year, 1, 1)), offsetMin) / 1000
            else -> nowMs / 1000 - period.days!! * 86_400L
        }
        val heroesD = async { runCatching { heroes() }.getOrDefault(emptyMap()) }
        val matchesD = async { matches(accountId, refresh) }
        val matesD = async { runCatching { players(accountId, "mate", fromS, false) }.getOrDefault(emptyList()) }
        val partyD = async { runCatching { players(accountId, "mate", fromS, true) }.getOrDefault(emptyList()) }
        val enemiesD = async { runCatching { players(accountId, "enemy", fromS, false) }.getOrDefault(emptyList()) }
        val detailD = async { runCatching { heroDetails(accountId, fromS) }.getOrDefault(emptyMap()) }
        val rankD = async { rank(accountId) }
        val all = matchesD.await()
        val ms = all.filter { (fromS == null || it.startS >= fromS) && (mode == DlMode.ALL || it.ranked == (mode == DlMode.RANKED)) }
        // Напарники и соперники — с API без разбивки по режиму: берём как есть, сортируем по числу матчей.
        val mates = matesD.await().sortedByDescending { it.matches }.take(15)
        val party = partyD.await().sortedByDescending { it.matches }.take(10)
        val enemies = enemiesD.await().sortedByDescending { it.matches }.take(10)
        val names = profiles(listOf(accountId) + mates.map { it.accountId } + party.map { it.accountId } + enemies.map { it.accountId })
        fun named(l: List<PlayerLine>) = l.map { p -> names[p.accountId]?.let { (n, a) -> p.copy(name = n, avatar = a) } ?: p }
        val heroes = heroesD.await()
        val details = detailD.await()
        compute(accountId, ms, heroes, details, offsetMin).copy(
            name = names[accountId]?.first, avatar = names[accountId]?.second, badge = rankD.await() ?: all.firstNotNullOfOrNull { it.badge },
            mates = named(mates), party = named(party), enemies = named(enemies),
        )
    }

    companion object {
        private val WEEKDAYS = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
        private val MONTHS = listOf("янв", "фев", "мар", "апр", "май", "июн", "июл", "авг", "сен", "окт", "ноя", "дек")
        private val TIERS = listOf("Obscurus", "Initiate", "Seeker", "Alchemist", "Arcanist", "Ritualist", "Emissary", "Archon", "Oracle", "Phantom", "Ascendant", "Eternus")

        /** Значок ранга: десятки — ступень (Initiate…Eternus), единицы — деление 1–6. */
        fun rankName(badge: Int?): String? {
            if (badge == null || badge <= 0) return null
            val tier = TIERS.getOrNull(badge / 10) ?: return null
            val sub = badge % 10
            return if (sub in 1..6) "$tier $sub" else tier
        }

        fun rankImage(badge: Int?): String? =
            badge?.takeIf { it / 10 in 1..11 && it % 10 in 1..6 }?.let { "https://api.deadlock-api.com/v1/assets/ranks/${it / 10}/${it % 10}/image" }

        fun profileUrl(accountId: Long) = "https://steamcommunity.com/profiles/${accountId + 76561197960265728L}"

        fun parseActive(it: JsonElement): ActiveMatch? {
            val id = it["match_id"].long ?: return null
            return ActiveMatch(
                id, it["start_time"].long ?: 0, it["match_mode"].long == 4L,
                mapOf(2 to (it["net_worth_team_0"].long?.toInt() ?: 0), 3 to (it["net_worth_team_1"].long?.toInt() ?: 0)),
                it["players"].list.mapIndexedNotNull { i, p ->
                    val account = p["account_id"].long ?: return@mapIndexedNotNull null
                    LivePlayer(i, account, "", (p["team"].long ?: 0).toInt() + 2, p["hero_id"].long?.toInt() ?: 0, 0, 0, 0, 0, 0)
                },
            )
        }

        /** Steam: ссылка на профиль, SteamID64 или номер аккаунта (friend code) → номер аккаунта. */
        fun accountId(input: String): Long? {
            val s = input.trim()
            Regex("""profiles/(\d{17})""").find(s)?.let { return it.groupValues[1].toLong() - 76561197960265728L }
            val n = s.toLongOrNull() ?: return null
            return if (n > 76561197960265728L) n - 76561197960265728L else n.takeIf { it > 0 }
        }

        fun parseMatch(it: JsonElement): DlMatch? {
            fun i(k: String) = it[k].long?.toInt() ?: 0
            val team = it["player_team"].long ?: return null
            return DlMatch(
                it["match_id"].long ?: return null, i("hero_id"), it["start_time"].long ?: 0, i("match_duration_s"),
                win = it["match_result"].long == team, ranked = it["match_mode"].long == 4L,
                kills = i("player_kills"), deaths = i("player_deaths"), assists = i("player_assists"), netWorth = i("net_worth"),
                lastHits = i("last_hits"), denies = i("denies"), level = i("hero_level"), badge = it["ranked_display_badge"].long?.toInt()?.takeIf { b -> b > 0 },
                abandoned = (it["abandoned_time_s"].long ?: 0) > 0,
            )
        }

        /** Всё, что считается по списку матчей (новые сверху). */
        fun compute(accountId: Long, ms: List<DlMatch>, heroes: Map<Int, DlHero>, details: Map<Int, HeroDetail>, offsetMin: Int): DlReport {
            val chrono = ms.sortedBy { it.startS }
            var run = 0; var bestW = 0; var worstL = 0
            for (m in chrono) {
                run = if (m.win) (if (run > 0) run + 1 else 1) else (if (run < 0) run - 1 else -1)
                bestW = max(bestW, run); worstL = max(worstL, -run)
            }
            val heroLines = ms.groupBy { it.heroId }.map { (id, l) ->
                HeroLine(
                    id, heroes[id], l.size, l.count { it.win }, l.sumOf { it.kills }, l.sumOf { it.deaths }, l.sumOf { it.assists },
                    l.sumOf { it.durationS.toLong() }, l.sumOf { it.netWorth.toLong() } * 60.0 / max(1L, l.sumOf { it.durationS.toLong() }),
                    l.maxOf { it.startS }, details[id],
                )
            }.sortedWith(compareByDescending<HeroLine> { it.matches }.thenByDescending { it.winrate })
            fun bucket(label: String, l: List<DlMatch>) = Bucket(label, l.size, l.count { it.win })
            val local = { m: DlMatch -> m.startS * 1000 }
            val byHour = (0 until 24).map { h -> bucket("$h", ms.filter { Calendar.localHour(local(it), offsetMin) == h }) }
            val byWeekday = (0 until 7).map { d ->
                bucket(WEEKDAYS[d], ms.filter { Calendar.localDate(local(it), offsetMin).dayOfWeek == d })
            }
            val byMonth = ms.groupBy { Calendar.localDate(local(it), offsetMin).let { d -> d.year * 100 + d.month } }.entries.sortedBy { it.key }.map { (k, l) ->
                bucket("${MONTHS[k % 100 - 1]} ${(k / 100) % 100}", l)
            }
            val byLength = listOf(0 to 25, 25 to 35, 35 to 45, 45 to 999).map { (a, b) ->
                bucket(if (b == 999) "> $a мин" else "$a–$b мин", ms.filter { it.durationS / 60 in a until b })
            }
            val total = ms.sumOf { it.durationS.toLong() }
            return DlReport(
                accountId, null, null, null,
                ms.size, ms.count { it.win }, ms.sumOf { it.kills }, ms.sumOf { it.deaths }, ms.sumOf { it.assists }, total,
                if (ms.isEmpty()) 0 else (total / ms.size).toInt(),
                ms.sumOf { it.netWorth.toLong() } * 60.0 / max(1L, total), if (ms.isEmpty()) 0.0 else ms.sumOf { it.lastHits }.toDouble() / ms.size,
                ms.count { it.abandoned }, run, bestW, worstL,
                ms.maxByOrNull { it.kills * 2 + it.assists - it.deaths },
                heroLines, emptyList(), emptyList(), emptyList(), ms.take(30), byHour, byWeekday, byMonth, byLength,
                chrono.filter { it.ranked && it.badge != null }.map { it.startS to it.badge!! }, heroes,
            )
        }
    }
}
