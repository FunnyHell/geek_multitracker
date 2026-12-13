package app.yearbook.hoyo

import app.yearbook.collector.hoyo.Banner
import app.yearbook.collector.hoyo.GachaPull
import app.yearbook.collector.hoyo.GachaStats
import app.yearbook.collector.hoyo.HoyoGame
import kotlin.test.Test
import kotlin.test.assertEquals

class GachaStatsTest {
    private fun pulls(vararg five: Pair<Int, String>): List<GachaPull> {
        val out = mutableListOf<GachaPull>()
        var n = 0
        for ((at, name) in five) {
            while (out.size < at - 1) out += GachaPull("${n++}", Banner.CHARACTER, "Sword", "Weapon", 3, 0)
            out += GachaPull("${n++}", Banner.CHARACTER, name, "Character", 5, 0)
        }
        return out
    }

    @Test
    fun pityAndFiftyFifty() {
        // 1-я пятёрка на 75-й крутке — стандартный Diluc (проигрыш), 2-я через 10 — гарант, 3-я через 80 — выигрыш.
        val p = pulls(75 to "Diluc", 85 to "Furina", 165 to "Neuvillette") + GachaPull("999", Banner.CHARACTER, "Sword", "Weapon", 3, 0)
        val s = GachaStats.compute(HoyoGame.GENSHIN, Banner.CHARACTER, p)
        assertEquals(listOf(80, 10, 75), s.fiveStars.map { it.pity })
        assertEquals(1, s.won5050)
        assertEquals(1, s.lost5050)
        assertEquals(true, s.fiveStars[1].guaranteed)
        assertEquals(1, s.pity)
        assertEquals(false, s.nextGuaranteed)
    }

    @Test
    fun findsUrlInCache() {
        val blob = "junk\u0000https://public-operation-hk4e-sg.hoyoverse.com/gacha_info/api/getGachaLog?win_mode=fullscreen&authkey=abc%2B1&lang=ru\u0000more"
        val url = HoyoGame.findUrl(blob)!!
        assertEquals(HoyoGame.GENSHIN, HoyoGame.ofUrl(url))
        assertEquals(true, url.endsWith("lang=ru"))
    }

    /** ZZZ с декабря 2026: getGachaLogV3; рядом в кэше — другие ссылки с authkey (опросы), их брать нельзя. */
    @Test
    fun findsVersionedUrlInCache() {
        val link = "https://public-operation-common-sg.hoyoverse.com/common/gacha_record/api/getGachaLogV3?authkey=abc%2B1&game_biz=nap_global&end_id="
        val url = HoyoGame.findUrl("https://webstatic.hoyoverse.com/survey/index.html?authkey=zzz\u0000$link\u0000https://gs.hoyoverse.com/nap/x.js\u0000")
        assertEquals(link, url)
        assertEquals(HoyoGame.ZZZ, HoyoGame.ofUrl(url!!))
    }

    @Test
    fun findsWuwaUrlInLog() {
        val log = "[2024] LogTemp: https://aki-gm-resources-oversea.aki-game.net/aki/gacha/index.html#/record?svr_id=abc&player_id=700&lang=en&gacha_id=4&gacha_type=6&svr_area=global&record_id=r1&resources_id=x more"
        val url = HoyoGame.findUrl(log)!!
        assertEquals(HoyoGame.WUWA, HoyoGame.ofUrl(url))
        assertEquals(true, url.endsWith("resources_id=x"))
    }

    @Test
    fun decodesObfuscatedWuwaLog() {
        val line = "[2026.12.11-01.12.01:527] \"https://aki-gm-resources-oversea.aki-game.net/aki/gacha/index.html#/record?svr_id=abc&player_id=600&record_id=r1&resources_id=x\"\r\n"
        val coded = ByteArray(line.length) { i -> line[i].code.let { if (it % 2 == 1) it xor 0xEF else it xor 0xA5 }.toByte() }
        assertEquals(line, HoyoGame.decodeWuwaLog(coded))
        assertEquals(line, HoyoGame.decodeWuwaLog(line.encodeToByteArray()), "старый открытый лог не портится")
        assertEquals(true, HoyoGame.findUrl(HoyoGame.decodeWuwaLog(coded))!!.endsWith("resources_id=x"))
    }

    @Test
    fun wuwaPityIsEighty() {
        assertEquals(80, HoyoGame.WUWA.hardPity(Banner.CHARACTER))
        assertEquals(90, HoyoGame.GENSHIN.hardPity(Banner.CHARACTER))
    }
}
