package app.yearbook.collector.hoyo

import app.yearbook.core.Calendar
import app.yearbook.core.CivilDate
import app.yearbook.core.Ids
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.sql.SqlPort
import app.yearbook.sync.SyncWriter
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/** Баннер в нормализованном виде (у каждой игры свои коды). */
enum class Banner(val title: String, val hardPity: Int) {
    CHARACTER("Персонажи (ивент)", 90), WEAPON("Оружие / конусы / амплификаторы", 80), STANDARD("Стандартный", 90),
    CHRONICLED("Хроники", 90), NOVICE("Новичка", 50), BANGBOO("Банбу", 80),
}

/**
 * Игры HoYoverse с историей круток. [code] — значение параметра gacha_type (или real_gacha_type у ZZZ),
 * по которому запрашивается каждый баннер. [standard5] — пятизвёздочные персонажи стандартного пула
 * (англ. имена, т.к. запрашиваем с lang=en-us): по ним определяется проигрыш 50/50.
 */
enum class HoyoGame(
    val title: String,
    val banners: List<Pair<String, Banner>>,
    val typeParam: String,
    val logs: List<String>,
    val standard5: Set<String>,
    /** ZZZ: S-ранг = 4, A = 3; остальные игры — 5/4 звезды. */
    val topRank: Int,
) {
    GENSHIN(
        "Genshin Impact",
        listOf("301" to Banner.CHARACTER, "302" to Banner.WEAPON, "200" to Banner.STANDARD, "500" to Banner.CHRONICLED, "100" to Banner.NOVICE),
        "gacha_type",
        listOf("miHoYo/Genshin Impact/output_log.txt", "miHoYo/原神/output_log.txt"),
        setOf("Diluc", "Jean", "Keqing", "Mona", "Qiqi", "Tighnari", "Dehya", "Yumemizuki Mizuki"),
        5,
    ),
    STAR_RAIL(
        "Honkai: Star Rail",
        listOf("11" to Banner.CHARACTER, "12" to Banner.WEAPON, "1" to Banner.STANDARD, "2" to Banner.NOVICE),
        "gacha_type",
        listOf("Cognosphere/Star Rail/Player.log", "miHoYo/崩坏：星穹铁道/Player.log"),
        setOf("Bailu", "Bronya", "Clara", "Gepard", "Himeko", "Welt", "Yanqing"),
        5,
    ),
    ZZZ(
        "Zenless Zone Zero",
        listOf("2" to Banner.CHARACTER, "3" to Banner.WEAPON, "1" to Banner.STANDARD, "5" to Banner.BANGBOO),
        "real_gacha_type",
        listOf("miHoYo/ZenlessZoneZero/Player.log", "miHoYo/绝区零/Player.log"),
        setOf("Grace", "Koleda", "Lycaon", "Nekomata", "Rina", "Soldier 11"),
        4,
    );

    companion object {
        /** Игра по адресу ссылки: hk4e — Genshin, hkrpg — Star Rail, nap — ZZZ. */
        fun ofUrl(url: String): HoyoGame? = when {
            "hk4e" in url -> GENSHIN
            "hkrpg" in url -> STAR_RAIL
            "nap" in url -> ZZZ
            else -> null
        }

        private val URL = Regex("""https://[^\s"'<>\u0000]+?/getGachaLog\?[^\s"'<>\u0000]+""")

        /** Последняя ссылка на историю круток в тексте (кэш браузера игры или то, что вставил пользователь). */
        fun findUrl(text: String): String? = URL.findAll(text).lastOrNull()?.value?.takeIf { "authkey=" in it }
    }
}

data class GachaPull(val id: String, val banner: Banner, val name: String, val type: String, val rarity: Int, val at: Long)

data class FiveStar(val name: String, val pity: Int, val at: Long, val lost: Boolean?, val guaranteed: Boolean)

data class BannerStats(
    val banner: Banner, val total: Int, val pity: Int, val pity4: Int, val fiveStars: List<FiveStar>, val fourStars: Int,
    val averagePity: Double?, val won5050: Int, val lost5050: Int, val nextGuaranteed: Boolean,
)

data class ImportResult(val game: HoyoGame, val uid: String, val added: Int)

/**
 * История круток через официальную ссылку с authkey (она же открывается в игре). Ссылка живёт ~сутки,
 * API отдаёт только последние 6 месяцев — поэтому импорт инкрементальный и всё копится в gacha_pull.
 */
class GachaService(private val http: HttpClient, private val sql: SqlPort, private val writer: SyncWriter) {

    suspend fun import(rawUrl: String, onProgress: (String) -> Unit = {}): ImportResult {
        val url = HoyoGame.findUrl(rawUrl) ?: rawUrl.trim().takeIf { it.startsWith("https://") && "authkey=" in it }
            ?: error("Это не ссылка на историю круток (нет authkey)")
        val game = HoyoGame.ofUrl(url) ?: error("Не удалось определить игру по ссылке")
        val base = url.substringBefore('?')
        val params = url.substringAfter('?').split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=') }
            .filterKeys { it !in setOf("gacha_type", "real_gacha_type", "page", "size", "end_id", "lang", "init_type", "begin_id") }
        var uid: String? = null
        var added = 0
        for ((code, banner) in game.banners) {
            onProgress("${game.title}: ${banner.title}…")
            val known = sql.query("SELECT pull_id FROM gacha_pull WHERE game = ? AND banner_type = ?", listOf(game.name, banner.name)) { it.string(0)!! }.toSet()
            var endId = "0"
            val fresh = mutableListOf<GachaPull>()
            page@ while (true) {
                val q = (params + mapOf(game.typeParam to code, "size" to "20", "end_id" to endId, "lang" to "en-us"))
                    .entries.joinToString("&") { "${it.key}=${it.value}" }
                val j = Json.parseToJsonElement(http.get("$base?$q").bodyAsText())
                val ret = j["retcode"].long ?: -1
                if (ret == -101L) error("Ссылка устарела (живёт ~24 ч) — откройте историю круток в игре и возьмите новую")
                if (ret != 0L) error("HoYoverse: ${j["message"].str ?: ret}")
                val tz = j["data"]["region_time_zone"].long?.toInt()
                val items = j["data"]["list"].list
                if (items.isEmpty()) break
                for (it in items) {
                    val id = it["id"].str ?: continue
                    if (id in known) break@page
                    uid = uid ?: it["uid"].str
                    val offsetMin = (tz ?: regionOffset(uid.orEmpty())) * 60
                    fresh += GachaPull(
                        id, banner, it["name"].str.orEmpty(), it["item_type"].str.orEmpty(),
                        rarity(game, it["rank_type"].str?.toIntOrNull() ?: 3), parseTime(it["time"].str.orEmpty(), offsetMin),
                    )
                }
                endId = items.last()["id"].str ?: break
                delay(300) // не долбить API
            }
            if (fresh.isNotEmpty()) {
                val u = uid ?: ""
                writer.write {
                    fresh.forEach { p ->
                        upsert(
                            "gacha_pull",
                            mapOf(
                                "id" to Ids.v5("gacha:${game.name}:$u:${p.id}"), "game" to game.name, "uid" to u, "pull_id" to p.id,
                                "banner_type" to p.banner.name, "item_name" to p.name, "item_type" to p.type, "rarity" to p.rarity.toLong(),
                                "pulled_at" to p.at,
                            ),
                        )
                    }
                }
                added += fresh.size
            }
        }
        return ImportResult(game, uid ?: "", added)
    }

    /** У ZZZ S=4, A=3, B=2 — приводим к привычным 5/4/3. */
    private fun rarity(game: HoyoGame, rank: Int) = if (game == HoyoGame.ZZZ) rank + 1 else rank

    /** Время в ответе — в часовом поясе сервера; если API его не сообщил — по первой цифре UID. */
    private fun regionOffset(uid: String): Int = when (uid.trimStart('1').firstOrNull()) {
        '6' -> -5 // Америка
        '7' -> 1 // Европа
        else -> 8 // Азия, TW/HK/MO, Китай
    }

    private fun parseTime(s: String, offsetMin: Int): Long {
        val m = Regex("""(\d{4})-(\d{2})-(\d{2}) (\d{2}):(\d{2}):(\d{2})""").find(s) ?: return 0
        val (y, mo, d, h, mi, se) = m.destructured
        val day = CivilDate(y.toInt(), mo.toInt(), d.toInt())
        return Calendar.startOfDayUtc(day, offsetMin) + (h.toLong() * 3600 + mi.toLong() * 60 + se.toLong()) * 1000
    }

    fun games(): List<HoyoGame> =
        sql.query("SELECT DISTINCT game FROM gacha_pull WHERE is_deleted = 0") { it.string(0)!! }.mapNotNull { n -> HoyoGame.entries.firstOrNull { it.name == n } }

    fun pulls(game: HoyoGame): List<GachaPull> = sql.query(
        "SELECT pull_id, banner_type, item_name, item_type, rarity, pulled_at FROM gacha_pull WHERE game = ? AND is_deleted = 0",
        listOf(game.name),
    ) { GachaPull(it.string(0)!!, Banner.valueOf(it.string(1)!!), it.string(2)!!, it.string(3)!!, it.long(4)!!.toInt(), it.long(5)!!) }
        // id круток растут со временем; длина выравнивается, чтобы сравнение строк совпадало с числовым
        .sortedBy { it.id.padStart(24, '0') }

    fun stats(game: HoyoGame): List<BannerStats> = pulls(game).groupBy { it.banner }.map { (banner, list) -> GachaStats.compute(game, banner, list) }
        .sortedBy { it.banner.ordinal }
}

object GachaStats {
    /** [pulls] — по возрастанию времени. 50/50 считается только для баннера персонажей: проигрыш — выпал стандартный персонаж. */
    fun compute(game: HoyoGame, banner: Banner, pulls: List<GachaPull>): BannerStats {
        var pity = 0
        var pity4 = 0
        var guaranteed = false
        var won = 0
        var lost = 0
        val five = mutableListOf<FiveStar>()
        for (p in pulls) {
            pity++; pity4++
            if (p.rarity >= 4) pity4 = 0
            if (p.rarity >= 5) {
                val isStandard = p.name in game.standard5
                val counts = banner == Banner.CHARACTER
                val lostIt = if (counts && !guaranteed) isStandard else null
                if (lostIt == true) lost++ else if (lostIt == false) won++
                five += FiveStar(p.name, pity, p.at, lostIt, counts && guaranteed)
                guaranteed = counts && isStandard
                pity = 0
            }
        }
        return BannerStats(
            banner, pulls.size, pity, pity4, five.reversed(), pulls.count { it.rarity == 4 },
            five.takeIf { it.isNotEmpty() }?.map { it.pity }?.average(), won, lost, guaranteed,
        )
    }
}
