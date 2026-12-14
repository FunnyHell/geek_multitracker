package app.yearbook.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayoutTest {
    private val defaults = Sections.menuDefaults(gacha = false)
    private fun names(l: List<LayoutItem<Destination>>) = l.filter { it.visible }.map { it.value }

    @Test
    fun savedLayoutSurvivesRoundTrip() {
        var l = Layout.update(defaults, Destination.ANIME) { it.copy(visible = false) }
        l = Layout.move(l, Destination.HABITS, Destination.GAMES)
        assertEquals(l, Layout.decode(Layout.encode(l), defaults))
        assertEquals(Destination.HABITS, l.first().value)
        val tiles = Layout.update(OverviewTile.defaults, OverviewTile.GAMES) { it.copy(size = TileSize.FULL.code) }
        assertEquals(tiles, Layout.decode(Layout.encode(tiles), OverviewTile.defaults))
    }

    @Test
    fun newItemsAppearNextToTheirNeighbourAndUnknownAreIgnored() {
        val l = Layout.decode("HABITS,NO_SUCH,GAMES,-ANIME", defaults)
        assertEquals(defaults.size, l.size)
        assertEquals(listOf(Destination.HABITS, Destination.WRAPPED, Destination.FRIENDS, Destination.GAMES, Destination.MUSIC), names(l).take(5))
        assertTrue(Destination.ANIME !in names(l))
        assertEquals(defaults, Layout.decode("", defaults))
        assertEquals(defaults, Layout.decode(null, defaults))
    }

    @Test
    fun stepSkipsHidden() {
        val l = Layout.update(defaults, Destination.MUSIC) { it.copy(visible = false) }
        val moved = Layout.step(l, Destination.GAMES, forward = true)
        assertEquals(listOf(Destination.ANIME, Destination.GAMES), names(moved).take(2))
        assertEquals(l, Layout.step(l, Destination.GAMES, forward = false))
        assertEquals(l.map { it.value }.toSet(), moved.map { it.value }.toSet())
    }

    @Test
    fun phoneBarKeepsOverviewAndDropsHiddenSections() {
        val all = Sections.menu.toSet() - Destination.GACHA
        assertEquals(
            listOf(Destination.OVERVIEW, Destination.GAMES, Destination.MEDIA, Destination.HABITS, Destination.WRAPPED),
            Sections.phoneBar(Sections.phoneDefaults, all),
        )
        assertEquals(listOf(Destination.OVERVIEW, Destination.WRAPPED), Sections.phoneBar(Sections.phoneDefaults, setOf(Destination.WRAPPED)))
        val many = Sections.phoneDefaults.map { it.copy(visible = true) }
        assertEquals(Sections.PHONE_LIMIT, Sections.phoneBar(many, all).size)
    }

    @Test
    fun hiddenSectionLeadsToOverview() {
        val all = Sections.menu.toSet()
        assertEquals(Destination.MUSIC, Sections.resolve(Destination.MEDIA, compact = false, all))
        assertEquals(Destination.ANIME, Sections.resolve(Destination.MEDIA, compact = false, all - Destination.MUSIC))
        assertEquals(Destination.OVERVIEW, Sections.resolve(Destination.GAMES, compact = false, all - Destination.GAMES))
        assertEquals(Destination.SETTINGS, Sections.resolve(Destination.SETTINGS, compact = true, emptySet()))
    }
}
