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
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/** Баннер в нормализованном виде (у каждой игры свои коды). */
enum class Banner(val title: String, val hardPity: Int) {
    CHARACTER("Персонажи (ивент)", 90), WEAPON("Оружие / конусы / амплификаторы", 80), STANDARD("Стандартный", 90),
    CHRONICLED("Хроники", 90), NOVICE("Новичка", 50), BANGBOO("Банбу", 80),
    STANDARD_WEAPON("Стандартное оружие", 80), NOVICE_SELECT("Новичка (выбор)", 80), NOVICE_THANKS("Новичка (благодарственный)", 80),
    VOYAGE_CHARACTER("Новое путешествие: персонажи", 80), VOYAGE_WEAPON("Новое путешествие: оружие", 80),
    COLLAB_CHARACTER("Коллаборация: персонажи", 80), COLLAB_WEAPON("Коллаборация: оружие", 80),
    REVERB_CHARACTER("Отголоски: персонажи", 80), REVERB_WEAPON("Отголоски: оружие", 80),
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
    ),

    /** Kuro Games: ссылка на историю «Созывов» пишется в Client.log в папке игры (см. [decodeWuwaLog]); запрос — POST, без страниц. */
    WUWA(
        "Wuthering Waves",
        listOf(
            "1" to Banner.CHARACTER, "2" to Banner.WEAPON, "3" to Banner.STANDARD, "4" to Banner.STANDARD_WEAPON,
            "5" to Banner.NOVICE, "6" to Banner.NOVICE_SELECT, "7" to Banner.NOVICE_THANKS,
            "8" to Banner.VOYAGE_CHARACTER, "9" to Banner.VOYAGE_WEAPON, "10" to Banner.COLLAB_CHARACTER, "11" to Banner.COLLAB_WEAPON,
            "12" to Banner.REVERB_CHARACTER, "13" to Banner.REVERB_WEAPON,
        ),
        "cardPoolType",
        emptyList(),
        setOf("Verina", "Encore", "Calcharo", "Lingyang", "Jianxin"),
        5,
    ),

    /**
     * История — веб-страница внутри игры, но ссылка на неё одноразовая: игра тратит билет при открытии, повторный запрос
     * получает invalid_ticket, а ответы на диск не попадают (проверено в декабре 2026).
     * Крутки вносят вручную ([GachaService.addManual]), проигрыш 50/50 отмечает сам пользователь.
     */
    SILVER_PALACE(
        "Silver Palace",
        listOf("" to Banner.CHARACTER, "" to Banner.WEAPON, "" to Banner.STANDARD, "" to Banner.NOVICE),
        "",
        emptyList(),
        emptySet(),
        5,
    );

    /** Автоматического импорта нет, только ручной ввод. */
    val manual: Boolean get() = this == SILVER_PALACE

    /** Название баннера; у Silver Palace вместо оружия «мотивы». */
    fun bannerTitle(banner: Banner): String = if (this == SILVER_PALACE && banner == Banner.WEAPON) "Мотивы (ивент)" else banner.title

    /** Валюта одной крутки (для оценки потраченного). */
    val currency: String get() = when (this) {
        GENSHIN -> "камней истока"; STAR_RAIL -> "звёздного нефрита"; ZZZ -> "полихрома"; WUWA -> "астритов"; SILVER_PALACE -> "кристаллов реактора"
    }

    /** Жёсткий гарант: у Wuthering Waves — 80 на всех баннерах, кроме баннера новичка; у Silver Palace ещё и 100 у персонажей. */
    fun hardPity(banner: Banner): Int = when {
        this == SILVER_PALACE && banner == Banner.CHARACTER -> 100
        (this == WUWA || this == SILVER_PALACE) && banner != Banner.NOVICE -> 80
        else -> banner.hardPity
    }

    companion object {
        /**
         * Client.log Wuthering Waves зашифрован побайтно: нечётный символ — XOR 0xEF, чётный — XOR 0xA5
         * (чётность шифробайта обратна чётности символа, поэтому раскодирование однозначно). Старые версии писали открытый текст.
         */
        fun decodeWuwaLog(bytes: ByteArray): String {
            val marker = "aki/gacha/index.html"
            val plain = CharArray(bytes.size) { (bytes[it].toInt() and 0xFF).toChar() }.concatToString()
            if (marker in plain) return plain
            return CharArray(bytes.size) {
                val b = bytes[it].toInt() and 0xFF
                (if (b % 2 == 0) b xor 0xEF else b xor 0xA5).toChar()
            }.concatToString()
        }

        /** Игра по адресу ссылки: hk4e — Genshin, hkrpg — Star Rail, nap — ZZZ. */
        fun ofUrl(url: String): HoyoGame? = when {
            "hk4e" in url -> GENSHIN
            "hkrpg" in url -> STAR_RAIL
            "nap" in url -> ZZZ
            "aki-gm" in url || "aki-game" in url -> WUWA
            else -> null
        }

        private val WUWA_URL = Regex("""https://aki-gm-resources[^\s"'<>\u0000]*?/aki/gacha/index\.html#/record\?[^\s"'<>\u0000]+""")

        /** У ZZZ адрес стал getGachaLogV3 (декабрь 2026), поэтому после getGachaLog допускается любая версия. */
        private val URL = Regex("""https://[^\s"'<>\u0000]+?/getGachaLog\w*\?[^\s"'<>\u0000]+""")

        /** Последняя ссылка на историю круток в тексте (кэш браузера игры или то, что вставил пользователь). */
        fun findUrl(text: String): String? =
            URL.findAll(text).lastOrNull()?.value?.takeIf { "authkey=" in it } ?: WUWA_URL.findAll(text).lastOrNull()?.value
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
            ?: error("Это не ссылка на историю круток")
        val game = HoyoGame.ofUrl(url) ?: error("Не удалось определить игру по ссылке")
        if (game == HoyoGame.WUWA) return importWuwa(url, onProgress)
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
                if (ret == -101L) error("ссылка устарела — откройте историю круток в игре и повторите")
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

    /**
     * Wuthering Waves: из ссылки `…/record?svr_id=&player_id=&record_id=&resources_id=&svr_area=&lang=` — POST на gmserver-api.
     * Ответ — все записи баннера (за ~полгода) без id; id строим из времени и порядка внутри одной секунды (10 круток разом).
     */
    private suspend fun importWuwa(url: String, onProgress: (String) -> Unit): ImportResult {
        val q = url.substringAfter("#/record?").split('&').filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
        val player = q["player_id"] ?: error("в ссылке нет player_id")
        val server = q["svr_id"] ?: error("в ссылке нет svr_id")
        val record = q["record_id"] ?: error("в ссылке нет record_id")
        val api = if (q["svr_area"] == "cn" || "aki-game.com" in url) "https://gmserver-api.aki-game2.com" else "https://gmserver-api.aki-game2.net"
        val game = HoyoGame.WUWA
        // Время в ответе — по серверу: Америка UTC−5, Европа UTC+1, остальные UTC+8. Сервер — первая цифра UID.
        val offsetMin = when (player.firstOrNull()) { '5' -> -5; '6' -> 1; else -> 8 } * 60
        var added = 0
        var answered = false
        for ((code, banner) in game.banners) {
            onProgress("${game.title}: ${banner.title}…")
            val body = buildJsonObject {
                put("playerId", player); put("serverId", server); put("recordId", record)
                put("cardPoolId", q["resources_id"].orEmpty()); put("cardPoolType", code.toInt()); put("languageCode", "en")
            }.toString()
            val r = http.post("$api/gacha/record/query") { contentType(ContentType.Application.Json); setBody(body) }
            val j = Json.parseToJsonElement(r.bodyAsText())
            if ((j["code"].long ?: -1) != 0L) {
                // Просроченная ссылка отвергается уже на первом баннере; отказ на редком баннере остальным не мешает.
                if (!answered) error("ссылка устарела — откройте историю «Созывов» в игре и повторите")
                continue
            }
            answered = true
            // Новые сверху → разворачиваем, нумеруем внутри одной секунды.
            val items = j["data"].list.reversed()
            val perSecond = HashMap<String, Int>()
            val pulls = items.map {
                val time = it["time"].str.orEmpty()
                val n = (perSecond[time] ?: 0) + 1
                perSecond[time] = n
                val digits = time.filter(Char::isDigit)
                GachaPull("$digits${n.toString().padStart(4, '0')}", banner, it["name"].str.orEmpty(), it["resourceType"].str.orEmpty(),
                    (it["qualityLevel"].long ?: 3).toInt(), parseTime(time, offsetMin))
            }
            val known = sql.query("SELECT pull_id FROM gacha_pull WHERE game = ? AND uid = ? AND banner_type = ?", listOf(game.name, player, banner.name)) { it.string(0)!! }.toSet()
            val fresh = pulls.filter { it.id !in known }
            if (fresh.isNotEmpty()) writer.write {
                fresh.forEach { p ->
                    upsert(
                        "gacha_pull",
                        mapOf(
                            "id" to Ids.v5("gacha:${game.name}:$player:${banner.name}:${p.id}"), "game" to game.name, "uid" to player, "pull_id" to p.id,
                            "banner_type" to banner.name, "item_name" to p.name, "item_type" to p.type, "rarity" to p.rarity.toLong(), "pulled_at" to p.at,
                        ),
                    )
                }
            }
            added += fresh.size
            delay(300)
        }
        return ImportResult(game, player, added)
    }

    /**
     * Внести [count] круток вручную. [five] — кто выпал на последней из них, null — пятёрок не было;
     * [lost] — выпал не тот, ради кого крутили (проигрыш 50/50).
     */
    fun addManual(game: HoyoGame, banner: Banner, count: Int, five: String?, lost: Boolean, now: Long) {
        require(game.manual && count in 1..MANUAL_MAX)
        // Порядок круток — по pull_id: время ввода и номер внутри него. Время двигаем вперёд, если ввели дважды за миг.
        val last = sql.query("SELECT MAX(pulled_at) FROM gacha_pull WHERE game = ?", listOf(game.name)) { it.long(0) }.firstOrNull() ?: 0L
        val at = maxOf(now, last + 1)
        writer.write {
            for (n in 1..count) {
                val top = n == count && five != null
                upsert(
                    "gacha_pull",
                    mapOf(
                        "id" to Ids.v7(at), "game" to game.name, "uid" to "", "pull_id" to "$at${n.toString().padStart(4, '0')}",
                        "banner_type" to banner.name, "item_name" to if (top) five!! else "", "item_type" to if (top && lost) LOST else "",
                        "rarity" to if (top) 5L else 3L, "pulled_at" to at,
                    ),
                )
            }
        }
    }

    /** Отменить последний ручной ввод на этом баннере. */
    fun undoManual(game: HoyoGame, banner: Banner) {
        require(game.manual)
        val ids = sql.query(
            "SELECT id FROM gacha_pull WHERE game = ?1 AND banner_type = ?2 AND is_deleted = 0 AND pulled_at = " +
                "(SELECT MAX(pulled_at) FROM gacha_pull WHERE game = ?1 AND banner_type = ?2 AND is_deleted = 0)",
            listOf(game.name, banner.name),
        ) { it.string(0)!! }
        if (ids.isNotEmpty()) writer.write { ids.forEach { softDelete("gacha_pull", it) } }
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
    ) { r ->
        // Баннер из более новой версии приложения (пришёл синхронизацией) пропускаем, а не падаем.
        Banner.entries.firstOrNull { it.name == r.string(1) }
            ?.let { GachaPull(r.string(0)!!, it, r.string(2)!!, r.string(3)!!, r.long(4)!!.toInt(), r.long(5)!!) }
    }.filterNotNull()
        // id круток растут со временем; длина выравнивается, чтобы сравнение строк совпадало с числовым
        .sortedBy { it.id.padStart(24, '0') }

    fun stats(game: HoyoGame): List<BannerStats> = pulls(game).groupBy { it.banner }.map { (banner, list) -> GachaStats.compute(game, banner, list) }
        .sortedBy { it.banner.ordinal }

    companion object {
        /** Отметка в item_type у внесённой вручную пятёрки: проигрыш 50/50. */
        const val LOST = "LOST"
        const val MANUAL_MAX = 1000
    }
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
                val isStandard = p.name in game.standard5 || p.type == GachaService.LOST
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
