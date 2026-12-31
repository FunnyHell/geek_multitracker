package app.yearbook.collector.process

import kotlinx.coroutines.sync.Mutex

/**
 * Снимки по одному: источники держат кэши (пути по PID, библиотека Steam) в обычных HashMap,
 * а одновременная запись из двух потоков портит такую таблицу. Снимок занимает миллисекунды, поэтому ждём на месте.
 */
class SynchronizedProbe(private val inner: ProcessProbe) : ProcessProbe {
    private val lock = Mutex()

    override fun snapshot(): ProcessSnapshot = locked { inner.snapshot() }
    override fun steamInstall(library: String, installDir: String): SteamInstall? = locked { inner.steamInstall(library, installDir) }

    private inline fun <T> locked(block: () -> T): T {
        while (!lock.tryLock()) platform.posix.usleep(1_000u)
        try {
            return block()
        } finally {
            lock.unlock()
        }
    }
}
