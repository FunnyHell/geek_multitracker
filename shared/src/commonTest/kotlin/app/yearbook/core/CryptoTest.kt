package app.yearbook.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CryptoTest {

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun hmacSha256Rfc4231Case2() {
        val mac = Crypto.hmacSha256("Jefe".encodeToByteArray(), "what do ya want for nothing?".encodeToByteArray())
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", mac.toHex())
    }

    @Test
    fun hkdfRfc5869Case1() {
        val okm = Crypto.hkdf(
            secret = hex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            salt = hex("000102030405060708090a0b0c"),
            info = hex("f0f1f2f3f4f5f6f7f8f9"),
            length = 42,
        )
        assertEquals(
            "3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865",
            okm.toHex(),
        )
    }

    @Test
    fun chacha20BlockRfc8439() {
        val key = hex("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f")
        val nonce = hex("000000090000004a00000000")
        val block = Crypto.chacha20Block(key, 1, nonce)
        assertEquals("10f1e7e4d13b5915500fdd1fa32071c4", block.copyOf(16).toHex())
    }

    @Test
    fun poly1305Rfc8439() {
        val key = hex("85d6be7857556d337f4452fe42d506a80103808afb0db2fd4abff6af4149f51b")
        val tag = Crypto.poly1305(key, "Cryptographic Forum Research Group".encodeToByteArray())
        assertEquals("a8061dc1305136c6c22b8baf0c0127a9", tag.toHex())
    }

    @Test
    fun aeadRfc8439Section282() {
        val key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val nonce = hex("070000004041424344454647")
        val aad = hex("50515253c0c1c2c3c4c5c6c7")
        val plain = ("Ladies and Gentlemen of the class of '99: If I could offer you only one tip " +
            "for the future, sunscreen would be it.").encodeToByteArray()
        val sealed = Crypto.seal(key, nonce, plain, aad)
        assertEquals("1ae10b594f09e26a7e902ecbd0600691", sealed.copyOfRange(sealed.size - 16, sealed.size).toHex())
        assertEquals("d31a8d34648e60db7b86afbc53ef7ec2", sealed.copyOf(16).toHex())
        assertContentEquals(plain, Crypto.open(key, nonce, sealed, aad))
        sealed[3] = (sealed[3].toInt() xor 1).toByte()
        assertNull(Crypto.open(key, nonce, sealed, aad))
    }
}
