package app.yearbook.core

import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Hybrid Logical Clock: 48 бит миллисекунд + 16 бит счётчика в одном Long.
 * Монотонен на устройстве даже при переводе часов назад и сохраняет причинность между устройствами:
 * изменение, сделанное после получения чужого изменения, всегда получает больший HLC.
 * Потокобезопасен (CAS), один экземпляр на процесс; при старте инициализируется максимумом из БД.
 */
@OptIn(ExperimentalAtomicApi::class)
class Hlc(private val wallClock: () -> Long, initial: Long = 0L) {

    private val last = AtomicLong(initial)

    val current: Long get() = last.load()

    fun now(): Long {
        while (true) {
            val prev = last.load()
            val wall = fromMs(wallClock())
            val next = if (wall > prev) wall else prev + 1
            if (last.compareAndSet(prev, next)) return next
        }
    }

    /** Учесть HLC входящего изменения: следующие локальные изменения будут строго позже. */
    fun observe(remote: Long) {
        while (true) {
            val prev = last.load()
            if (remote <= prev || last.compareAndSet(prev, remote)) return
        }
    }

    companion object {
        const val COUNTER_BITS = 16
        fun physicalMs(hlc: Long): Long = hlc ushr COUNTER_BITS
        fun fromMs(ms: Long): Long = ms shl COUNTER_BITS

        /** Расхождение, при котором UI предупреждает о неверных часах удалённого устройства. */
        const val MAX_DRIFT_MS = 60_000L
    }
}

/** Источник времени устройства. Смещение берётся для конкретного момента (переходы на летнее время). */
interface WallClock {
    fun nowMs(): Long
    fun utcOffsetMinutes(atMs: Long): Int
}

/** Часы с фиксированным смещением: тесты и платформы, где зона известна заранее. */
class FixedOffsetClock(private val offsetMinutes: Int, private val now: () -> Long) : WallClock {
    override fun nowMs(): Long = now()
    override fun utcOffsetMinutes(atMs: Long): Int = offsetMinutes
}
