package app.yearbook.net

import app.yearbook.collector.AuthRequiredException
import app.yearbook.collector.RateLimitedException
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.plugin
import app.yearbook.log.Log
import kotlinx.coroutines.CancellationException
import kotlin.time.TimeSource
import io.ktor.client.plugins.UserAgent
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodedPath
import io.ktor.http.isSuccess
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds

/**
 * Общий HTTP-клиент. Движок выбирается платформой (OkHttp / WinHttp / Curl) — подключён зависимостями.
 * Ответы разбираются как JsonElement: API Spotify/Steam/MAL то и дело удаляют поля, и навигация по дереву
 * с null-безопасными аксессорами переживает это без падений, в отличие от строгих DTO.
 */
object Http {
    /**
     * Хост сервера аккаунта. К нему сначала идём напрямую, а системный прокси — запасной путь: VPN-прокси
     * часто не пускает на домашний сервер или на нестандартный порт. См. [ProxyRules].
     */
    @Volatile
    var ownServerHost: String? = null

    /** Свой движок вместо движка по умолчанию (Windows-демон: прокси системы). */
    @Volatile
    var engineFactory: (() -> HttpClientEngine)? = null

    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun client(): HttpClient = (engineFactory?.let { HttpClient(it()) { setup() } } ?: HttpClient { setup() }).also(::logCalls)

    /** Каждый запрос — в журнал: метод, хост и путь (без параметров), ответ и время. Успешные — только в подробном журнале. */
    private fun logCalls(client: HttpClient) {
        client.plugin(HttpSend).intercept { request ->
            val mark = TimeSource.Monotonic.markNow()
            val where = "${request.method.value} ${request.url.host}${request.url.encodedPath}"
            try {
                val call = execute(request)
                val code = call.response.status.value
                val ms = mark.elapsedNow().inWholeMilliseconds
                if (code >= 400) Log.w("http", "$where → $code за $ms мс") else Log.d("http") { "$where → $code за $ms мс" }
                call
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w("http", "$where: ${e::class.simpleName}: ${e.message} (через ${mark.elapsedNow().inWholeMilliseconds} мс)")
                throw e
            }
        }
    }

    private fun HttpClientConfig<*>.setup() {
        install(HttpTimeout) {
            requestTimeoutMillis = 30_000
            connectTimeoutMillis = 15_000
        }
        install(UserAgent) { agent = "Yearbook/1.0 (personal activity tracker)" }
        expectSuccess = false
    }

    /** Проверка статуса: 401 → нужен вход, 429 → пауза по Retry-After, прочее → исключение с телом. */
    suspend fun HttpResponse.jsonOrThrow(service: String): JsonElement {
        when {
            status == HttpStatusCode.Unauthorized -> throw AuthRequiredException("вход или ключ больше не действует, подключите $service заново")
            status == HttpStatusCode.Forbidden -> {
                // Причина бывает и не во входе (подписка, регион, режим разработчика), поэтому показываем слова сервиса.
                val text = runCatching { json.parseToJsonElement(bodyAsText()) }.getOrNull()
                    ?.let { it["error"]["message"].str ?: it["message"].str ?: it["error"].str }
                throw AuthRequiredException("$service отказал в доступе (403)" + (text?.let { ": ${it.take(200)}" } ?: ""))
            }
            status == HttpStatusCode.TooManyRequests -> {
                val retry = headers["Retry-After"]?.toLongOrNull() ?: 60
                throw RateLimitedException(retry.seconds, "$service: превышен лимит запросов")
            }
            !status.isSuccess() -> throw HttpStatusException(status.value, "$service: HTTP ${status.value} ${bodyAsText().take(200)}")
        }
        val text = bodyAsText()
        return if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
    }
}

/** Ответ с ошибкой, для которой нет отдельного исключения. */
class HttpStatusException(val status: Int, message: String) : IllegalStateException(message)

// Null-безопасная навигация по JSON.
operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
operator fun JsonElement?.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)
val JsonElement?.str: String? get() = (this as? JsonPrimitive)?.contentOrNull
val JsonElement?.long: Long? get() = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
val JsonElement?.double: Double? get() = (this as? JsonPrimitive)?.doubleOrNull
val JsonElement?.bool: Boolean? get() = (this as? JsonPrimitive)?.booleanOrNull
val JsonElement?.list: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()
