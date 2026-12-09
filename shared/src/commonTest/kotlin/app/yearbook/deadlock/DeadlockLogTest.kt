package app.yearbook.deadlock

import app.yearbook.collector.deadlock.DeadlockLive
import app.yearbook.collector.deadlock.DeadlockLogTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeadlockLogTest {
    private fun tracker() = DeadlockLogTracker({ 2026 }) { _, mo, d, h, mi, s -> ((((mo * 100L + d) * 100 + h) * 100 + mi) * 100 + s) }

    @Test
    fun matchLifecycle() {
        val t = tracker()
        t.feed("12/05 23:28:03 [Client] Map: \"dl_hideout\"")
        assertNull(t.state)
        t.feed("12/05 23:28:51 Lobby 102202411321700160 for Match 150974447 created")
        assertEquals(150974447L, t.state!!.matchId)
        assertEquals(1205232851L, t.state!!.startedAtMs)
        assertEquals(false, t.state!!.ended)
        assertEquals(false, t.feed("12/05 23:30:27 [PanoramaScript] [UltCutIn] [154.88s] hero: artist"))
        t.feed("12/05 23:44:48 OnGameStateChanged: PostGame (8)")
        assertEquals(true, t.state!!.ended)
    }

    @Test
    fun hideoutEndsAbandonedMatch() {
        val t = tracker()
        t.feed("12/05 23:28:51 Lobby 1 for Match 7 created")
        t.feed("12/05 23:50:00 [Client] Map: \"dl_hideout\"")
        assertEquals(true, t.state!!.ended)
    }

    @Test
    fun parsesLiveRow() {
        val p = DeadlockLive.parseRow("""{"tick":6156,"entity_index":4,"steam":76561198077094475,"name":"Naplace","team":2,"hero":3,"nw":1500,"k":1,"d":0,"a":2,"lvl":3}""")!!
        assertEquals(116828747L, p.accountId); assertEquals(2, p.team); assertEquals(1500, p.netWorth); assertEquals(4, p.slot)
    }
}
