package app.yearbook.android

import app.yearbook.log.Log
import app.yearbook.android.widget.refreshWidgets
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorHost
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.collector.usage.UsageEvent
import app.yearbook.collector.usage.UsageSessionBuilder
import app.yearbook.core.Ids
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * Периодическая работа на Android: облачные коллекторы (с арендой — если ПК в сети и держит её,
 * телефон пропускает опрос), UsageStats по белому списку, синхронизация с пирами и relay.
 */
class CollectWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as YearbookApplication
        val graph = app.graph
        graph.settings[LAST_RUN] = graph.clock.nowMs().toString()
        Log.i("worker", "фоновый сбор, попытка ${runAttemptCount + 1}")
        runCatching { graph.connections.sync() }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "подключения с других устройств", it) } // до сбора
        val collectors = graph.cloudCollectors() + UsageStatsCollector(applicationContext, graph.ingest, graph.sql, graph.clock::nowMs)
        val host = CollectorHost(
            collectors, graph.leases, graph.clock::nowMs, graph.authAlerts,
            onAuthProblem = { AuthProblemNotifier.show(applicationContext, it) },
        )
        for (c in collectors) {
            runCatching { c.start(); host.runOnce(c) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "${c.id}: сбор не удался", it) }
        }
        runCatching { app.sync.autoSync(maxAgeMs = 60_000, pushNow = true) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "синхронизация", it) }
        runCatching { NewAppsNotifier.check(applicationContext, graph) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "новые приложения", it) }
        runCatching { refreshWidgets(applicationContext) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "виджеты", it) }
        Log.i("worker", "фоновый сбор закончен")
        return Result.success()
    }

    companion object {
        const val NAME = "yearbook-collect"
        private const val LAST_RUN = "collect.last_run"
        private const val STALE_MS = 5 * 60_000L

        /** Приложение открыли: обновить данные, если последний сбор был давно. */
        fun runIfStale(context: Context) {
            val graph = (context.applicationContext as YearbookApplication).graph
            val last = graph.settings[LAST_RUN]?.toLongOrNull() ?: 0
            if (graph.clock.nowMs() - last > STALE_MS) runNow(context)
        }

        fun runNow(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "$NAME-now", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<CollectWorker>().build(),
            )
        }
    }
}

/** Разовая отправка после закрытия приложения. Без сети ждёт её появления, сам по себе телефон не будит. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Log.i("worker", "отправка неотправленного")
        runCatching { (applicationContext as YearbookApplication).sync.autoSync(maxAgeMs = 60_000, pushNow = true) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("worker", "отправка не удалась", it) }
        return Result.success()
    }

    companion object {
        fun enqueue(context: Context) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "yearbook-push", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            )
        }
    }
}

/**
 * Время в мобильных играх и читалках по UsageStatsManager. Система хранит события несколько дней,
 * поэтому ежечасного опроса достаточно; курсор — в local_state. Приложения, привязанные к игре
 * (tracked_app.game_id), пишутся как сессии игры — и объединяются с ПК-сессиями той же игры.
 */
class UsageStatsCollector(
    private val context: Context,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
) : ActivityCollector {
    override val id = "android-usage"
    override val kind = CollectorKind.LOCAL_OBSERVE
    override fun interval(state: HostState): Duration = 1.hours

    override suspend fun collect() {
        val apps = sql.query(
            "SELECT id, package_name, game_id, habit_id FROM tracked_app WHERE is_enabled = 1 AND is_deleted = 0 AND package_name NOT LIKE 'exe:%'",
        ) { listOf(it.string(0)!!, it.string(1)!!, it.string(2), it.string(3)) }.associateBy { it[1]!! }
        if (apps.isEmpty()) return
        val cursorKey = "usage_cursor"
        val now = nowMs()
        val from = sql.queryOne("SELECT CAST(value AS INTEGER) FROM local_state WHERE key = ?", listOf(cursorKey)) { it.long(0) }
            ?: (now - 24 * 3_600_000L)
        val usm = context.getSystemService(UsageStatsManager::class.java)
        val events = ArrayList<UsageEvent>()
        val raw = usm.queryEvents(from, now)
        val e = UsageEvents.Event()
        while (raw.hasNextEvent()) {
            raw.getNextEvent(e)
            val type = when (e.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEvent.Type.FOREGROUND
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> UsageEvent.Type.BACKGROUND
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> UsageEvent.Type.SCREEN_OFF
                else -> null
            } ?: continue
            events += UsageEvent(e.packageName, e.timeStamp, type)
        }
        // Незакрытую сессию не пишем: курсор остаётся на её начале, и она будет досчитана в следующий раз.
        val sessions = UsageSessionBuilder.build(events, apps.keys, upTo = now)
        val open = sessions.lastOrNull()?.takeIf { it.endMs == now }
        for (s in sessions) {
            if (s === open) continue
            val (appId, _, gameId, habitId) = apps.getValue(s.packageName)
            val id = Ids.v5("usage:${ingest.deviceId}:${s.packageName}:${s.startMs}")
            ingest.writerForCollectors.write {
                upsert(
                    "activity_session",
                    mapOf(
                        // Игра → сессия игры; привязано к привычке → сессия привычки (app_id по схеме пуст); иначе — приложение.
                        "id" to id,
                        "kind" to when { gameId != null -> SessionKind.GAME; habitId != null -> SessionKind.HABIT; else -> SessionKind.APP }.name,
                        "source" to SessionSource.ANDROID_USAGE.name, "game_id" to gameId,
                        "app_id" to appId.takeIf { habitId == null || gameId != null }, "habit_id" to habitId.takeIf { gameId == null },
                        "started_at" to s.startMs, "ended_at" to s.endMs, "utc_offset_min" to ingest.utcOffset(s.startMs),
                    ),
                )
            }
        }
        sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf(cursorKey, (open?.startMs ?: now).toString()),
        )
    }
}
