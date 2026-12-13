package app.yearbook.collector.process

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class SynchronizedProbeTest {
    /** Как настоящий источник: кэш по PID пополняется и чистится на каждом снимке. */
    private class CachingProbe : ProcessProbe {
        private val cache = HashMap<Long, String>()
        private var round = 0L
        override fun snapshot(): ProcessSnapshot {
            round++
            val pids = (0L until 200L).map { it * 7 + round % 50 }
            val list = pids.map { pid -> RunningProcess(pid, "p$pid", cache.getOrPut(pid) { "path$pid" }) }
            cache.keys.retainAll(pids.toHashSet())
            return ProcessSnapshot(list, emptyList(), null, null)
        }
    }

    @Test
    fun parallelSnapshotsKeepCacheIntact() = runBlocking {
        val probe = SynchronizedProbe(CachingProbe())
        List(4) {
            launch(Dispatchers.Default) {
                repeat(500) {
                    val s = probe.snapshot()
                    assertEquals(200, s.processes.size)
                    s.processes.forEach { assertEquals("path${it.pid}", it.path) }
                }
            }
        }.joinAll()
    }
}
