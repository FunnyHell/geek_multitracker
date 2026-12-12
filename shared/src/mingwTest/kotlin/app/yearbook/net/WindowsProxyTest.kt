package app.yearbook.net

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.http.parameters
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.runBlocking
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals

/** Живая проверка WinHTTP через прокси системы: YEARBOOK_PROXY_TEST=1 ./gradlew :shared:mingwX64Test --tests '*WindowsProxyTest*' */
@OptIn(ExperimentalForeignApi::class)
class WindowsProxyTest {
    private fun client(proxy: String?) = HttpClient(ProxyRoutingEngine { proxy }) { install(HttpTimeout) { requestTimeoutMillis = 20_000 }; expectSuccess = false }

    @Test
    fun goesThroughProxyAndFallsBack() = runBlocking {
        if (getenv("YEARBOOK_PROXY_TEST")?.toKString() != "1") return@runBlocking
        val system = WindowsProxy.current()
        println("прокси системы: $system")
        client(system).use { http ->
            assertEquals(405, http.get("https://myanimelist.net/v1/oauth2/token").status.value)
            // Тот же запрос, что завершает вход: неверный код MAL отвергает сам, а не сеть.
            val r = http.submitForm("https://myanimelist.net/v1/oauth2/token", parameters { append("grant_type", "authorization_code"); append("code", "x"); append("client_id", "x") })
            println("обмен кода: ${r.status}")
            assertEquals(true, r.status.value in 400..401)
        }
        // Прокси в настройках есть, но не запущен.
        client("127.0.0.1:59321").use { http -> assertEquals(401, http.get("https://api.spotify.com/v1/me").status.value) }
    }
}
