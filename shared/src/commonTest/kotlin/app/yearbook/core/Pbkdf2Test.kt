package app.yearbook.core

import kotlin.test.Test
import kotlin.test.assertEquals

class Pbkdf2Test {
    @Test
    fun rfcVectors() {
        val p = "password".encodeToByteArray()
        val s = "salt".encodeToByteArray()
        assertEquals("120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b", Crypto.pbkdf2(p, s, 1).toHex())
        assertEquals("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43", Crypto.pbkdf2(p, s, 2).toHex())
        assertEquals("c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a", Crypto.pbkdf2(p, s, 4096).toHex())
    }
}
