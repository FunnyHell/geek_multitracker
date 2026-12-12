package app.yearbook.net

import kotlin.test.Test
import kotlin.test.assertEquals

class ProxyRulesTest {
    @Test
    fun parsesSystemFormats() {
        assertEquals("127.0.0.1:10809", ProxyRules.parse("127.0.0.1:10809"))
        assertEquals("p:2", ProxyRules.parse("http=p:1;https=p:2;socks=p:3"))
        assertEquals("host:8080", ProxyRules.parse("http://user:pass@host:8080/"))
        assertEquals(null, ProxyRules.parse("socks=p:3"))
        assertEquals(null, ProxyRules.parse(""))
        assertEquals(null, ProxyRules.parse(null))
    }

    @Test
    fun choosesRoute() {
        val p = "127.0.0.1:10809"
        assertEquals(listOf(p, null), ProxyRules.routes("api.myanimelist.net", p, "185.0.0.1"))
        assertEquals(listOf(null, p), ProxyRules.routes("185.0.0.1", p, "185.0.0.1"))
        assertEquals(listOf<String?>(null), ProxyRules.routes("192.168.1.5", p, null))
        assertEquals(listOf<String?>(null), ProxyRules.routes("172.20.0.1", p, null))
        assertEquals(listOf<String?>(null), ProxyRules.routes("example.org", null, null))
    }
}
