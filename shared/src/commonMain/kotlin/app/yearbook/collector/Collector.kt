package app.yearbook.collector

import app.yearbook.log.Log
import app.yearbook.sync.LeaseManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

enum class CollectorKind {
    /** Опрос облачного API: нужна аренда, чтобы два устройства не тратили квоту одновременно. */
    CLOUD_POLL,
    /** Наблюдение за этим устройством (процессы, UsageStats): аренда не нужна. */
    LOCAL_OBSERVE,
}

/** Условия, от которых зависит частота опроса. */
data class HostState(val onBattery: Boolean = false, val gameRunning: Boolean = false, val userIdle: Boolean = false)

/**
 * Модульный источник данных. Каждый коллектор независим: его можно отключить в настройках,
 * добавить новый — реализовать интерфейс и зарегистрировать в [CollectorHost].
 */
interface ActivityCollector {
    val id: String
    val kind: CollectorKind

    /** Области аренды (по одной на аккаунт); пусто для LOCAL_OBSERVE. */
    fun leaseScopes(): List<String> = emptyList()

    fun interval(state: HostState): Duration

    /** Вызывается один раз при старте хоста: восстановление открытых сессий и т. п. */
    suspend fun start() {}

    suspend fun collect()

    suspend fun stop() {}
}

/** Ошибка с подсказкой, когда повторить (HTTP 429 Retry-After). */
class RateLimitedException(val retryAfter: Duration, message: String) : Exception(message)

/** Нет авторизации (токен отозван): коллектор ждёт повторного входа, UI показывает предупреждение. */
class AuthRequiredException(message: String) : Exception(message)

data class CollectorStatus(
    val id: String,
    val lastSuccessAt: Long? = null,
    val lastError: String? = null,
    val needsAuth: Boolean = false,
    val skippedByLease: Boolean = false,
)

/**
 * Хост коллекторов: свой цикл на каждый коллектор, аренда для облачных, экспоненциальный backoff
 * на ошибки (до часа), уважение Retry-After. Один экземпляр на процесс-коллектор (демон или Android).
 */
class CollectorHost(
    private val collectors: List<ActivityCollector>,
    private val leases: LeaseManager,
    private val nowMs: () -> Long,
    private val alerts: AuthAlerts? = null,
    /** Сервис просит войти заново: показать уведомление. */
    private val onAuthProblem: (AuthProblem) -> Unit = {},
    private val state: () -> HostState = { HostState() },
) {
    init { alerts?.retain(collectors.map { it.id }) }

    private val _status = MutableStateFlow(collectors.associate { it.id to CollectorStatus(it.id) })
    val status: StateFlow<Map<String, CollectorStatus>> = _status
    private val jobs = ArrayList<Job>()
    private val wakeups = HashMap<String, MutableStateFlow<Int>>()

    fun start(scope: CoroutineScope) {
        for (c in collectors) {
            val wake = MutableStateFlow(0).also { wakeups[c.id] = it }
            jobs += scope.launch {
                Log.i("collect", "${c.id}: запуск")
                runCatching { c.start() }.onFailure {
                    Log.w("collect", "${c.id}: не запустился", it)
                    update(c.id) { s -> s.copy(lastError = it.message) }
                }
                var failures = 0
                while (isActive) {
                    val pause = try {
                        runOnce(c)
                        failures = 0
                        c.interval(state())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RateLimitedException) {
                        Log.i("collect", "${c.id}: лимит запросов, пауза ${e.retryAfter}")
                        update(c.id) { it.copy(lastError = e.message) }
                        e.retryAfter
                    } catch (e: AuthRequiredException) {
                        Log.w("collect", "${c.id}: нужно войти заново — ${e.message}")
                        update(c.id) { it.copy(lastError = e.message, needsAuth = true) }
                        1.hours
                    } catch (e: Exception) {
                        failures++
                        Log.w("collect", "${c.id}: ошибка, попытка $failures, следующая через ${backoff(failures)}", e)
                        update(c.id) { it.copy(lastError = e.message ?: e::class.simpleName) }
                        backoff(failures)
                    }
                    sleepOrWake(pause, wake)
                }
            }
        }
    }

    /** Внеочередной запуск коллектора (кнопка «Обновить», событие окна Spotify). */
    fun poke(id: String) { wakeups[id]?.let { it.value = it.value + 1 } }

    suspend fun runOnce(c: ActivityCollector) {
        if (c.kind == CollectorKind.CLOUD_POLL) {
            val scopes = c.leaseScopes()
            if (scopes.isNotEmpty() && scopes.none { leases.tryAcquire(it) }) {
                update(c.id) { it.copy(skippedByLease = true) }
                Log.d("collect") { "${c.id}: собирает другое устройство" }
                return
            }
        }
        val mark = kotlin.time.TimeSource.Monotonic.markNow()
        try {
            c.collect()
        } catch (e: AuthRequiredException) {
            alerts?.failed(c.id, e.message.orEmpty())?.let(onAuthProblem)
            throw e
        }
        alerts?.worked(c.id)
        Log.d("collect") { "${c.id}: собрано за ${mark.elapsedNow().inWholeMilliseconds} мс" }
        update(c.id) { it.copy(lastSuccessAt = nowMs(), lastError = null, needsAuth = false, skippedByLease = false) }
    }

    suspend fun stop() {
        jobs.forEach { it.cancel() }
        // Дождаться идущего сбора: иначе stop() коллектора меняет его состояние одновременно с collect().
        withTimeoutOrNull(5.seconds) { jobs.joinAll() }
        collectors.forEach { c -> runCatching { c.stop() }.onFailure { Log.w("collect", "${c.id}: ошибка при остановке", it) } }
        Log.i("collect", "остановлены: ${collectors.joinToString { it.id }}")
    }

    private suspend fun sleepOrWake(pause: Duration, wake: MutableStateFlow<Int>) {
        val start = wake.value
        var left = pause
        val step = 1.seconds
        while (left > Duration.ZERO && wake.value == start) {
            val d = if (left < step) left else step
            delay(d)
            left -= d
        }
    }

    private fun update(id: String, f: (CollectorStatus) -> CollectorStatus) {
        _status.update { all -> all + (id to f(all.getValue(id))) }
    }

    companion object {
        fun backoff(failures: Int): Duration {
            val seconds = 30L shl (failures - 1).coerceIn(0, 7)
            return minOf(seconds, 3600L).seconds
        }
    }
}
