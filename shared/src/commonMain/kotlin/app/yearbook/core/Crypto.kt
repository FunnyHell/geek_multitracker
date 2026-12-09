package app.yearbook.core

/**
 * HMAC-SHA256, HKDF и ChaCha20-Poly1305 (RFC 8439) без зависимостей — общие для всех таргетов.
 * Используются для аутентификации пиров по общему секрету сопряжения и шифрования кадров
 * синхронизации (в LAN и через relay, который видит только шифротекст).
 */
object Crypto {

    fun hmacSha256(key: ByteArray, message: ByteArray): ByteArray {
        val block = 64
        val k = if (key.size > block) Hashing.sha256(key) else key
        val padded = k.copyOf(block)
        val ipad = ByteArray(block) { (padded[it].toInt() xor 0x36).toByte() }
        val opad = ByteArray(block) { (padded[it].toInt() xor 0x5c).toByte() }
        return Hashing.sha256(opad + Hashing.sha256(ipad + message))
    }

    /** PBKDF2-HMAC-SHA256 (RFC 8018), один блок (32 байта) — растягивание пароля на клиенте. */
    fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int): ByteArray {
        var u = hmacSha256(password, salt + byteArrayOf(0, 0, 0, 1))
        val out = u.copyOf()
        repeat(iterations - 1) {
            u = hmacSha256(password, u)
            for (i in out.indices) out[i] = (out[i].toInt() xor u[i].toInt()).toByte()
        }
        return out
    }

    /** HKDF-SHA256 (RFC 5869). */
    fun hkdf(secret: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, secret)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            t = hmacSha256(prk, t + info + byteArrayOf(counter.toByte()))
            val n = minOf(t.size, length - offset)
            t.copyInto(out, offset, 0, n)
            offset += n
            counter++
        }
        return out
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    // ---- ChaCha20 ----

    private fun quarterRound(s: IntArray, a: Int, b: Int, c: Int, d: Int) {
        s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(16)
        s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(12)
        s[a] += s[b]; s[d] = (s[d] xor s[a]).rotateLeft(8)
        s[c] += s[d]; s[b] = (s[b] xor s[c]).rotateLeft(7)
    }

    private fun ByteArray.intLE(at: Int): Int =
        (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8) or
            ((this[at + 2].toInt() and 0xFF) shl 16) or ((this[at + 3].toInt() and 0xFF) shl 24)

    fun chacha20Block(key: ByteArray, counter: Int, nonce: ByteArray): ByteArray {
        val state = IntArray(16)
        state[0] = 0x61707865; state[1] = 0x3320646e; state[2] = 0x79622d32; state[3] = 0x6b206574
        for (i in 0 until 8) state[4 + i] = key.intLE(i * 4)
        state[12] = counter
        for (i in 0 until 3) state[13 + i] = nonce.intLE(i * 4)
        val w = state.copyOf()
        repeat(10) {
            quarterRound(w, 0, 4, 8, 12); quarterRound(w, 1, 5, 9, 13)
            quarterRound(w, 2, 6, 10, 14); quarterRound(w, 3, 7, 11, 15)
            quarterRound(w, 0, 5, 10, 15); quarterRound(w, 1, 6, 11, 12)
            quarterRound(w, 2, 7, 8, 13); quarterRound(w, 3, 4, 9, 14)
        }
        val out = ByteArray(64)
        for (i in 0 until 16) {
            val v = w[i] + state[i]
            for (j in 0 until 4) out[i * 4 + j] = (v ushr (8 * j)).toByte()
        }
        return out
    }

    fun chacha20(key: ByteArray, counter: Int, nonce: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(data.size)
        var block = counter
        var offset = 0
        while (offset < data.size) {
            val ks = chacha20Block(key, block++, nonce)
            val n = minOf(64, data.size - offset)
            for (i in 0 until n) out[offset + i] = (data[offset + i].toInt() xor ks[i].toInt()).toByte()
            offset += n
        }
        return out
    }

    // ---- Poly1305: 26-битные лимбы, как в poly1305-donna ----

    fun poly1305(key: ByteArray, msg: ByteArray): ByteArray {
        val r0 = (key.intLE(0)) and 0x3ffffff
        val r1 = (key.intLE(3) ushr 2) and 0x3ffff03
        val r2 = (key.intLE(6) ushr 4) and 0x3ffc0ff
        val r3 = (key.intLE(9) ushr 6) and 0x3f03fff
        val r4 = (key.intLE(12) ushr 8) and 0x00fffff
        val s1 = r1 * 5L; val s2 = r2 * 5L; val s3 = r3 * 5L; val s4 = r4 * 5L
        var h0 = 0L; var h1 = 0L; var h2 = 0L; var h3 = 0L; var h4 = 0L
        var offset = 0
        val buf = ByteArray(17)
        while (offset < msg.size) {
            val n = minOf(16, msg.size - offset)
            buf.fill(0)
            msg.copyInto(buf, 0, offset, offset + n)
            buf[n] = 1
            val hibit = if (n == 16) (1L shl 24) else 0L
            if (n < 16) buf[16] = 0
            h0 += (buf.intLE(0).toLong() and 0x3ffffff)
            h1 += ((buf.intLE(3).toLong() ushr 2) and 0x3ffffff)
            h2 += ((buf.intLE(6).toLong() ushr 4) and 0x3ffffff)
            h3 += ((buf.intLE(9).toLong() ushr 6) and 0x3ffffff)
            h4 += if (n == 16) (((buf.intLE(12).toLong() and 0xFFFFFFFFL) ushr 8) or hibit)
            else ((buf.intLE(12).toLong() and 0xFFFFFFFFL) ushr 8) or ((buf[16].toLong() and 0xFF) shl 24)
            val d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1
            var d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2
            var d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3
            var d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4
            var d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0
            var c = d0 ushr 26; h0 = d0 and 0x3ffffff
            d1 += c; c = d1 ushr 26; h1 = d1 and 0x3ffffff
            d2 += c; c = d2 ushr 26; h2 = d2 and 0x3ffffff
            d3 += c; c = d3 ushr 26; h3 = d3 and 0x3ffffff
            d4 += c; c = d4 ushr 26; h4 = d4 and 0x3ffffff
            h0 += c * 5; c = h0 ushr 26; h0 = h0 and 0x3ffffff
            h1 += c
            offset += n
        }
        var c = h1 ushr 26; h1 = h1 and 0x3ffffff
        h2 += c; c = h2 ushr 26; h2 = h2 and 0x3ffffff
        h3 += c; c = h3 ushr 26; h3 = h3 and 0x3ffffff
        h4 += c; c = h4 ushr 26; h4 = h4 and 0x3ffffff
        h0 += c * 5; c = h0 ushr 26; h0 = h0 and 0x3ffffff
        h1 += c
        var g0 = h0 + 5; c = g0 ushr 26; g0 = g0 and 0x3ffffff
        var g1 = h1 + c; c = g1 ushr 26; g1 = g1 and 0x3ffffff
        var g2 = h2 + c; c = g2 ushr 26; g2 = g2 and 0x3ffffff
        var g3 = h3 + c; c = g3 ushr 26; g3 = g3 and 0x3ffffff
        val g4 = h4 + c - (1L shl 26)
        if (g4 >= 0) { h0 = g0; h1 = g1; h2 = g2; h3 = g3; h4 = g4 }
        val f0 = ((h0) or (h1 shl 26)) and 0xFFFFFFFFL
        val f1 = ((h1 ushr 6) or (h2 shl 20)) and 0xFFFFFFFFL
        val f2 = ((h2 ushr 12) or (h3 shl 14)) and 0xFFFFFFFFL
        val f3 = ((h3 ushr 18) or (h4 shl 8)) and 0xFFFFFFFFL
        var acc = f0 + (key.intLE(16).toLong() and 0xFFFFFFFFL)
        val out = ByteArray(16)
        fun put(i: Int, v: Long) { for (j in 0 until 4) out[i * 4 + j] = (v ushr (8 * j)).toByte() }
        put(0, acc)
        acc = f1 + (key.intLE(20).toLong() and 0xFFFFFFFFL) + (acc ushr 32); put(1, acc)
        acc = f2 + (key.intLE(24).toLong() and 0xFFFFFFFFL) + (acc ushr 32); put(2, acc)
        acc = f3 + (key.intLE(28).toLong() and 0xFFFFFFFFL) + (acc ushr 32); put(3, acc)
        return out
    }

    private fun aeadMac(otk: ByteArray, aad: ByteArray, cipher: ByteArray): ByteArray {
        fun pad(n: Int) = ByteArray((16 - n % 16) % 16)
        fun le64(v: Long) = ByteArray(8) { (v ushr (8 * it)).toByte() }
        return poly1305(otk, aad + pad(aad.size) + cipher + pad(cipher.size) + le64(aad.size.toLong()) + le64(cipher.size.toLong()))
    }

    /** Возвращает шифротекст + 16 байт тега. Nonce — 12 байт, уникален для ключа. */
    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val otk = chacha20Block(key, 0, nonce).copyOf(32)
        val cipher = chacha20(key, 1, nonce, plaintext)
        return cipher + aeadMac(otk, aad, cipher)
    }

    /** Расшифровка; null, если тег не сошёлся (подмена или неверный ключ). */
    fun open(key: ByteArray, nonce: ByteArray, sealed: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray? {
        if (sealed.size < 16) return null
        val cipher = sealed.copyOfRange(0, sealed.size - 16)
        val tag = sealed.copyOfRange(sealed.size - 16, sealed.size)
        val otk = chacha20Block(key, 0, nonce).copyOf(32)
        if (!constantTimeEquals(tag, aeadMac(otk, aad, cipher))) return null
        return chacha20(key, 1, nonce, cipher)
    }
}
