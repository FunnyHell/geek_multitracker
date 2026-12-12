package app.yearbook.core

import kotlin.random.Random
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Криптостойкий генератор для ключей, токенов и nonce. [Random.Default] для этого не годится: его состояние можно
 * подобрать. [Uuid.random] на всех платформах берёт случайность у ОС (SecureRandom, getrandom, BCryptGenRandom).
 */
@OptIn(ExperimentalUuidApi::class)
object SecureRandom : Random() {
    override fun nextBits(bitCount: Int): Int {
        if (bitCount == 0) return 0
        val b = Uuid.random().toByteArray() // первые 4 байта UUIDv4 полностью случайны
        val v = (b[0].toInt() and 0xFF shl 24) or (b[1].toInt() and 0xFF shl 16) or (b[2].toInt() and 0xFF shl 8) or (b[3].toInt() and 0xFF)
        return v ushr (32 - bitCount)
    }
}
