package app.yearbook.core

import app.yearbook.sync.RowCodec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CoreTest {

    @Test
    fun sha1MatchesKnownVectors() {
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", Hashing.sha1(ByteArray(0)).toHex())
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", Hashing.sha1("abc".encodeToByteArray()).toHex())
        val long = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
        assertEquals("84983e441c3bd26ebaae4aa1f95129e5e54670f1", Hashing.sha1(long.encodeToByteArray()).toHex())
    }

    @Test
    fun sha256MatchesKnownVectors() {
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            Hashing.sha256(ByteArray(0)).toHex(),
        )
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Hashing.sha256("abc".encodeToByteArray()).toHex(),
        )
        val million = ByteArray(1_000_000) { 'a'.code.toByte() }
        assertEquals(
            "cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0",
            Hashing.sha256(million).toHex(),
        )
    }

    @Test
    fun uuidV5IsDeterministicAndVersioned() {
        val a = Ids.gameBySteam(1245620)
        assertEquals(a, Ids.gameBySteam(1245620))
        assertNotEquals(a, Ids.gameBySteam(1245621))
        assertEquals('5', a[14])
        assertTrue(a[19] in "89ab")
    }

    @Test
    fun uuidV7KeepsTimestampAndSortsByTime() {
        val t = 1_765_000_000_000L
        val a = Ids.v7(t)
        val b = Ids.v7(t + 1)
        assertEquals(t, Ids.timestampOfV7(a))
        assertEquals('7', a[14])
        assertTrue(a < b)
    }

    @Test
    fun hlcIsMonotonicWhenClockGoesBack() {
        var wall = 10_000L
        val hlc = Hlc({ wall })
        val first = hlc.now()
        wall = 5_000L
        val second = hlc.now()
        assertTrue(second > first)
        assertEquals(10_000L, Hlc.physicalMs(second))
    }

    @Test
    fun hlcObservedRemoteOrdersLocalEventsAfterIt() {
        val hlc = Hlc({ 1_000L })
        val remote = Hlc.fromMs(50_000L) + 7
        hlc.observe(remote)
        assertTrue(hlc.now() > remote)
    }

    @Test
    fun rowCodecRoundTrip() {
        val row = linkedMapOf<String, Any?>(
            "id" to "x", "n" to -42L, "big" to Long.MAX_VALUE, "d" to 3.25, "nil" to null,
            "s" to "Привет, 世界", "b" to byteArrayOf(0, 1, -1),
        )
        val back = RowCodec.decode(RowCodec.encode(row))
        assertEquals(row.keys.toList(), back.keys.toList())
        assertEquals(-42L, back["n"])
        assertEquals(Long.MAX_VALUE, back["big"])
        assertEquals(3.25, back["d"])
        assertEquals(null, back["nil"])
        assertEquals("Привет, 世界", back["s"])
        assertContentEquals(byteArrayOf(0, 1, -1), back["b"] as ByteArray)
    }

    @Test
    fun normalizeTitleIgnoresCaseAndPunctuation() {
        assertEquals("genshin impact", normalizeTitle("Genshin Impact™"))
        assertEquals("the witcher 3 wild hunt", normalizeTitle("The Witcher® 3: Wild Hunt"))
    }
}
