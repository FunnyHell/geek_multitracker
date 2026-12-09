package app.yearbook.sync

import app.yearbook.core.Ids
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne

/**
 * Регистрация устройства в синхронизируемой таблице device: имя, платформа, приоритет аренды.
 * ПК (всегда включён, без батареи) получает больший приоритет, чем ноутбук и телефон.
 */
object DeviceRegistry {
    const val PRIORITY_DESKTOP = 30L
    const val PRIORITY_LAPTOP = 20L
    const val PRIORITY_TABLET = 10L
    const val PRIORITY_PHONE = 0L

    fun register(writer: SyncWriter, name: String, platform: String, formFactor: String, priority: Long, nowMs: Long) {
        writer.write {
            upsert(
                "device",
                mapOf(
                    "id" to writer.deviceId, "name" to name, "platform" to platform, "form_factor" to formFactor,
                    "lease_priority" to priority, "last_seen_at" to nowMs,
                ),
            )
        }
    }
}

/**
 * Аренда права опрашивать облачный API (scope = "steam:<steamid>").
 * Не гарантия единственности (устройства синхронизируются эпизодически), а экономия квоты:
 * корректность обеспечивают детерминированные id и объединение интервалов.
 *
 * Правила: своя или свободная аренда продлевается; чужая действующая — уважается;
 * просроченную чужую устройство с меньшим приоритетом забирает только после дополнительной паузы,
 * давая шанс более приоритетному устройству.
 */
class LeaseManager(
    private val sql: SqlPort,
    private val writer: SyncWriter,
    private val nowMs: () -> Long,
) {
    class LeaseState(val holder: String, val expiresAt: Long)

    fun current(scope: String): LeaseState? =
        sql.queryOne("SELECT holder_device_id, expires_at FROM sync_lease WHERE scope = ? AND is_deleted = 0", listOf(scope)) {
            LeaseState(it.string(0)!!, it.long(1)!!)
        }

    fun tryAcquire(scope: String, ttlMs: Long = DEFAULT_TTL_MS): Boolean {
        val now = nowMs()
        val me = writer.deviceId
        val lease = current(scope)
        val canTake = when {
            lease == null -> true
            lease.holder == me -> true
            lease.expiresAt > now -> false
            else -> {
                val mine = priorityOf(me)
                val theirs = priorityOf(lease.holder)
                mine >= theirs || now > lease.expiresAt + ttlMs
            }
        }
        if (!canTake) return false
        writer.write {
            upsert(
                "sync_lease",
                mapOf("id" to Ids.lease(scope), "scope" to scope, "holder_device_id" to me, "expires_at" to now + ttlMs),
            )
        }
        return true
    }

    fun release(scope: String) {
        val lease = current(scope) ?: return
        if (lease.holder != writer.deviceId) return
        writer.write {
            upsert(
                "sync_lease",
                mapOf("id" to Ids.lease(scope), "scope" to scope, "holder_device_id" to writer.deviceId, "expires_at" to 0L),
            )
        }
    }

    private fun priorityOf(deviceId: String): Long =
        sql.queryOne("SELECT lease_priority FROM device WHERE id = ?", listOf(deviceId)) { it.long(0) } ?: 0L

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60_000L
        const val RENEW_EVERY_MS = 3 * 60_000L
    }
}
