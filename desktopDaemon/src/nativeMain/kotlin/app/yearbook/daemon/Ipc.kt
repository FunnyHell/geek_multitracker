package app.yearbook.daemon

import app.yearbook.auth.OAuthProvider
import app.yearbook.auth.Pkce
import app.yearbook.core.Crypto
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.http.decodeURLPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes

/**
 * Локальный API демона для UI-процесса: только 127.0.0.1, каждый запрос — с токеном из lock-файла
 * (файл доступен только пользователю). Ответы — простой текст: UI и демон собираются из одного репозитория.
 */
class IpcServer(private val daemon: Daemon, private val token: String) {
    private var server: EmbeddedServer<*, *>? = null
    private val graph get() = daemon.graph

    suspend fun start(): Int {
        val s = embeddedServer(CIO, port = 0, host = "127.0.0.1") {
            install(createApplicationPlugin("token") {
                onCall { call ->
                    val given = call.request.headers["X-Yearbook-Token"].orEmpty().encodeToByteArray()
                    val path = call.request.uri.substringBefore('?')
                    if (!Crypto.constantTimeEquals(given, token.encodeToByteArray())) {
                        app.yearbook.log.Log.w("ipc", "запрос без верного токена: $path")
                        call.respond(HttpStatusCode.Forbidden)
                    } else if (path != "/ping" && path != "/status" && !path.startsWith("/vault/")) {
                        app.yearbook.log.Log.i("ipc", "${call.request.local.method.value} $path")
                    }
                }
            })
            routing {
                get("/ping") { call.respondText("ok") }
                get("/status") {
                    call.respondText(
                        daemon.status.values.joinToString("\n") {
                            listOf(it.id, it.lastSuccessAt?.toString().orEmpty(), it.lastError.orEmpty().replace('\t', ' ').replace('\n', ' '),
                                if (it.needsAuth) "1" else "0", if (it.skippedByLease) "1" else "0").joinToString("\t")
                        },
                    )
                }
                post("/reload") { daemon.reloadCollectors(); call.respondText("ok") }
                post("/timers") { daemon.host.updateTray(); call.respondText("ok") }
                post("/show") { daemon.host.launchUi(); call.respondText("ok") }
                // Штатный выход (как «Выход» в трее) — нужен установщику обновлений.
                post("/quit") { call.respondText("ok"); daemon.quit() }
                post("/notify") {
                    val (title, text) = call.receiveText().split('\n', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
                    daemon.host.notify(title, text)
                    call.respondText("ok")
                }
                post("/autostart") { daemon.applyAutostart(); call.respondText("ok") }
                // Окно открыли или развернули: подтянуть новое с других устройств, ответа не ждут.
                post("/sync/auto") { daemon.scope.launch(Dispatchers.IO) { daemon.sync.autoSync(maxAgeMs = 60_000) }; call.respondText("ok") }
                post("/sync") { call.respondText(daemon.sync.syncAll()) }
                get("/pairing") {
                    val link = daemon.sync.createPairingLink() ?: return@get call.respond(HttpStatusCode.ServiceUnavailable, "Нет сетевого адреса")
                    call.respondText(link)
                }
                post("/pair") {
                    val uri = call.receiveText().trim()
                    runCatching { daemon.sync.pairWith(uri) }
                        .onSuccess { call.respondText(it) }
                        .onFailure { call.respond(HttpStatusCode.BadGateway, it.message ?: "Ошибка сопряжения") }
                }
                post("/login/{provider}") { login(call) }
                get("/vault/{key}") {
                    val v = graph.vault.load(key(call)) ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.respondBytes(v, ContentType.Application.OctetStream)
                }
                put("/vault/{key}") {
                    graph.vault.save(key(call), call.receive<ByteArray>())
                    daemon.reloadCollectors()
                    call.respondText("ok")
                }
                delete("/vault/{key}") { graph.vault.delete(key(call)); call.respondText("ok") }
            }
        }.start(wait = false)
        server = s
        return s.engine.resolvedConnectors().first().port
    }

    private fun key(call: ApplicationCall) = call.parameters["key"].orEmpty().decodeURLPart()

    private suspend fun login(call: ApplicationCall) {
        val provider: OAuthProvider = when (call.parameters["provider"]) {
            "spotify" -> graph.spotifyProvider()
            "mal" -> graph.malProvider()
            else -> null
        } ?: return call.respond(HttpStatusCode.BadRequest, "Сначала укажите Client ID")
        runCatching { OAuthLoopback(daemon.host).authorize(provider) }
            .onSuccess { code -> runCatching { graph.tokens(provider).exchange(code.first, code.second) }
                .onSuccess { daemon.reloadCollectors(); call.respondText("ok") }
                .onFailure { call.respond(HttpStatusCode.BadGateway, it.message ?: "Обмен кода не удался") } }
            .onFailure { call.respond(HttpStatusCode.BadGateway, it.message ?: "Вход не завершён") }
    }

    fun stop() { server?.stop(200, 1_000) }
}

/**
 * OAuth на десктопе: временный сервер на фиксированном loopback-порту (его нужно указать в настройках
 * приложения Spotify/MAL), открытие браузера, ожидание redirect с кодом.
 */
class OAuthLoopback(private val host: NativeHost) {
    suspend fun authorize(provider: OAuthProvider): Pair<String, app.yearbook.auth.PkcePair> {
        val pkce = Pkce.generate(provider.challengeMethod)
        val result = CompletableDeferred<Result<String>>()
        val server = embeddedServer(CIO, port = PORT, host = "127.0.0.1") {
            routing {
                get("/callback/{provider}") {
                    val r = Pkce.parseRedirect("http://127.0.0.1${call.request.uri}", pkce.state)
                    call.respondText(
                        if (r.isSuccess) "<h3>Готово — вход выполнен. Окно можно закрыть.</h3>" else "<h3>Вход не выполнен: ${r.exceptionOrNull()?.message}</h3>",
                        ContentType.Text.Html,
                    )
                    result.complete(r)
                }
            }
        }.start(wait = false)
        try {
            host.openUrl(Pkce.authorizationUrl(provider, pkce))
            val code = withTimeout(5.minutes) { result.await() }.getOrThrow()
            return code to pkce
        } finally {
            server.stop(100, 500)
        }
    }

    companion object {
        const val PORT = 43123
    }
}
