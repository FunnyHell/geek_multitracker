package app.yearbook.collector.metadata

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.core.normalizeTitle
import app.yearbook.ingest.GameMetadata
import app.yearbook.ingest.Ingest
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.bool
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.parameters
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

interface GameMetadataSource {
    suspend fun search(title: String): GameMetadata?
}

/**
 * IGDB (Twitch): токен приложения по client_credentials, запросы на языке Apicalypse.
 * Лимит 4 запроса в секунду — коллектор метаданных обрабатывает по несколько игр за проход.
 */
class IgdbSource(
    private val http: HttpClient,
    private val clientId: String,
    private val clientSecret: String,
    private val nowMs: () -> Long,
) : GameMetadataSource {
    private var token: Pair<String, Long>? = null

    private suspend fun token(): String {
        token?.takeIf { it.second > nowMs() + 60_000 }?.let { return it.first }
        val j = http.submitForm(
            "https://id.twitch.tv/oauth2/token",
            parameters { append("client_id", clientId); append("client_secret", clientSecret); append("grant_type", "client_credentials") },
        ).jsonOrThrow("IGDB")
        val t = (j["access_token"].str ?: error("IGDB: нет токена")) to nowMs() + (j["expires_in"].long ?: 3600) * 1000
        token = t
        return t.first
    }

    override suspend fun search(title: String): GameMetadata? {
        val safe = title.replace("\"", " ")
        val j = http.post("https://api.igdb.com/v4/games") {
            header("Client-ID", clientId)
            header("Authorization", "Bearer ${token()}")
            setBody(
                "search \"$safe\"; fields name,first_release_date,genres.name,cover.image_id," +
                    "involved_companies.company.name,involved_companies.developer; limit 5;",
            )
        }.jsonOrThrow("IGDB")
        val best = MetadataMatch.best(title, j.list) { it["name"].str } ?: return null
        return GameMetadata(
            igdbId = best["id"].long,
            title = best["name"].str,
            coverUrl = best["cover"]["image_id"].str?.let { "https://images.igdb.com/igdb/image/upload/t_cover_big/$it.jpg" },
            releaseYear = best["first_release_date"].long?.let { app.yearbook.core.Calendar.localDate(it * 1000, 0).year },
            developer = best["involved_companies"].list.firstOrNull { it["developer"].bool == true }?.get("company")?.get("name").str,
            genres = best["genres"].list.mapNotNull { it["name"].str },
        )
    }
}

/** RAWG — запасной источник (ключ бесплатный, https://rawg.io/apidocs). */
class RawgSource(private val http: HttpClient, private val apiKey: String) : GameMetadataSource {
    override suspend fun search(title: String): GameMetadata? {
        val j = http.get("https://api.rawg.io/api/games") {
            parameter("key", apiKey)
            parameter("search", title)
            parameter("page_size", 5)
        }.jsonOrThrow("RAWG")
        val best = MetadataMatch.best(title, j["results"].list) { it["name"].str } ?: return null
        return GameMetadata(
            rawgId = best["id"].long,
            title = best["name"].str,
            coverUrl = best["background_image"].str,
            releaseYear = best["released"].str?.take(4)?.toIntOrNull(),
            genres = best["genres"].list.mapNotNull { it["name"].str },
        )
    }
}

object MetadataMatch {
    /** Точное совпадение нормализованного названия, иначе первый результат, начинающийся так же. */
    fun <T> best(title: String, results: List<T>, name: (T) -> String?): T? {
        val n = normalizeTitle(title)
        return results.firstOrNull { name(it)?.let(::normalizeTitle) == n }
            ?: results.firstOrNull { r -> name(r)?.let(::normalizeTitle)?.let { it.startsWith(n) || n.startsWith(it) } == true }
    }
}

/** Фоновое обогащение каталога: жанры, обложки, год. Игры без найденных метаданных повторно не запрашиваются до перезапуска. */
class MetadataCollector(
    private val sources: List<GameMetadataSource>,
    private val ingest: Ingest,
    private val perRun: Int = 4,
) : ActivityCollector {
    override val id = "metadata"
    override val kind = CollectorKind.LOCAL_OBSERVE
    private val misses = HashSet<String>()

    override fun interval(state: HostState): Duration = if (state.gameRunning) 30.minutes else 5.minutes

    override suspend fun collect() {
        val pending = ingest.gamesWithoutMetadata(perRun + misses.size).filter { it.first !in misses }.take(perRun)
        for ((gameId, title) in pending) {
            val meta = sources.firstNotNullOfOrNull { s -> runCatching { s.search(title) }.getOrNull() }
            if (meta == null) misses += gameId else ingest.applyMetadata(gameId, meta)
        }
    }
}
