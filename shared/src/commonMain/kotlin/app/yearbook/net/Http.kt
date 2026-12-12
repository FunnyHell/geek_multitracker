package app.yearbook.net

import app.yearbook.collector.AuthRequiredException
import app.yearbook.collector.RateLimitedException
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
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
     * часто не пускает на домашний сервер или на нестандартный порт. Учитывает SystemProxy (десктоп).
     */
    @Volatile
    var ownServerHost: String? = null

    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun client(): HttpClient = HttpClient {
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
            status == HttpStatusCode.Unauthorized || status == HttpStatusCode.Forbidden ->
                throw AuthRequiredException("$service: ${status.value} — требуется повторный вход")
            status == HttpStatusCode.TooManyRequests -> {
                val retry = headers["Retry-After"]?.toLongOrNull() ?: 60
                throw RateLimitedException(retry.seconds, "$service: превышен лимит запросов")
            }
            !status.isSuccess() -> throw IllegalStateException("$service: HTTP ${status.value} ${bodyAsText().take(200)}")
        }
        val text = bodyAsText()
        return if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
    }
}

// Null-безопасная навигация по JSON.
operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)
operator fun JsonElement?.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)
val JsonElement?.str: String? get() = (this as? JsonPrimitive)?.contentOrNull
val JsonElement?.long: Long? get() = (this as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() }
val JsonElement?.double: Double? get() = (this as? JsonPrimitive)?.doubleOrNull
val JsonElement?.bool: Boolean? get() = (this as? JsonPrimitive)?.booleanOrNull
val JsonElement?.list: List<JsonElement> get() = (this as? JsonArray) ?: emptyList()
