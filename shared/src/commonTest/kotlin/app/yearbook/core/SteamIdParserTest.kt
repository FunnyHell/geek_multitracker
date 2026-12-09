package app.yearbook.core

import app.yearbook.collector.steam.SteamIdParser
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SteamIdParserTest {
    @Test fun parsesProfileUrlAndBareId() {
        assertEquals("76561197960287930", SteamIdParser.fromText("https://steamcommunity.com/profiles/76561197960287930/"))
        assertEquals("76561197960287930", SteamIdParser.fromText(" 76561197960287930 "))
        assertNull(SteamIdParser.fromText("https://steamcommunity.com/id/gabelogannewell"))
        assertEquals("gabelogannewell", SteamIdParser.vanityName("https://steamcommunity.com/id/gabelogannewell/"))
    }

    @Test fun prefersMostRecentLogin() {
        val vdf = """
            "users"
            {
                "76561197960287930"
                {
                    "AccountName"		"old"
                    "MostRecent"		"0"
                }
                "76561198000000001"
                {
                    "AccountName"		"me"
                    "MostRecent"		"1"
                }
            }
        """.trimIndent()
        assertEquals("76561198000000001", SteamIdParser.fromLoginUsers(vdf))
        assertNull(SteamIdParser.fromLoginUsers("\"users\" { }"))
    }
}
