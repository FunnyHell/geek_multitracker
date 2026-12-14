package app.yearbook.collector

import app.yearbook.collector.hoyo.Banner
import app.yearbook.collector.hoyo.GachaService
import app.yearbook.collector.hoyo.HoyoGame
import app.yearbook.testing.JdbcSqlPort
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import kotlin.test.Test
import kotlin.test.assertEquals

class ManualGachaTest {
    private val game = HoyoGame.SILVER_PALACE

    @Test
    fun manualPullsCountPityAndCanBeUndone() {
        val sql = JdbcSqlPort.withSchema()
        val gacha = GachaService(HttpClient(MockEngine { respondOk() }), sql, SyncWriter(sql, DeviceIdentity.load(sql) { 1L }) { 1L })
        // Всё в одну миллисекунду: порядок ввода должен сохраниться.
        gacha.addManual(game, Banner.CHARACTER, 60, "Rex", lost = true, now = 1_000)
        gacha.addManual(game, Banner.CHARACTER, 10, null, lost = false, now = 1_000)
        gacha.addManual(game, Banner.CHARACTER, 25, "Cinderella", lost = false, now = 1_000)
        gacha.addManual(game, Banner.CHARACTER, 7, null, lost = false, now = 1_000)
        gacha.addManual(game, Banner.WEAPON, 3, null, lost = false, now = 1_000)
        val s = gacha.stats(game).first { it.banner == Banner.CHARACTER }
        assertEquals(listOf("Cinderella" to 35, "Rex" to 60), s.fiveStars.map { it.name to it.pity })
        assertEquals(listOf(true, false), s.fiveStars.map { it.guaranteed })
        assertEquals(listOf(102, 7, 1, 0), listOf(s.total, s.pity, s.lost5050, s.won5050))
        gacha.undoManual(game, Banner.CHARACTER)
        assertEquals(0, gacha.stats(game).first { it.banner == Banner.CHARACTER }.pity)
        assertEquals(3, gacha.stats(game).first { it.banner == Banner.WEAPON }.pity, "другой баннер не тронут")
        assertEquals(listOf(100, 80, 80, 50), game.banners.map { game.hardPity(it.second) })
    }
}
