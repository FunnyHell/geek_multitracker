package app.yearbook.collector

import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals

class GameStatusTest {
    @Test
    fun statusLivesNextToRatingWithoutMixing() {
        val sql = JdbcSqlPort.withSchema()
        val ratings = Ratings(sql, SyncWriter(sql, DeviceIdentity.load(sql) { 0L }) { 0L })
        ratings.set(RatedKind.GAME, "g1", 9)
        ratings.set(RatedKind.GAME_STATUS, "g1", GameStatus.COMPLETED.code)
        assertEquals(mapOf("g1" to 9), ratings.all(RatedKind.GAME), "статус не попадает в оценки")
        assertEquals(GameStatus.COMPLETED, GameStatus.of(ratings.get(RatedKind.GAME_STATUS, "g1")))
        ratings.set(RatedKind.GAME_STATUS, "g1", 0)
        assertEquals(null, GameStatus.of(ratings.get(RatedKind.GAME_STATUS, "g1")))
        assertEquals(9, ratings.get(RatedKind.GAME, "g1"))
        assertEquals(GameStatus.entries.size, GameStatus.entries.map { it.code }.toSet().size)
    }
}
