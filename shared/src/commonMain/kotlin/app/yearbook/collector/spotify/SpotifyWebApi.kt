package app.yearbook.collector.spotify

import app.yearbook.auth.TokenManager
import app.yearbook.collector.youtube.TitleReader
import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.bool
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.json.JsonElement

/**
 * Spotify Web API в режиме Development Mode (с февраля 2026: Premium, один Client ID, до 5 пользователей).
 * Используются только сохранившиеся эндпоинты: /me, /me/player/recently-played, /me/player/currently-playing,
 * /artists/{id} (пакетный /artists?ids= удалён), /playlists/{id}.
 */
class SpotifyWebApi(private val http: HttpClient, private val tokens: TokenManager) : SpotifyApi {

    private suspend fun get(path: String, vararg params: Pair<String, Any?>): Pair<HttpStatusCode, JsonElement> {
        val r = http.get("$BASE$path") {
            bearerAuth(tokens.accessToken())
            params.forEach { (k, v) -> if (v != null) parameter(k, v) }
        }
        if (r.status == HttpStatusCode.NoContent) return r.status to kotlinx.serialization.json.JsonNull
        return r.status to r.jsonOrThrow("Spotify")
    }

    override suspend fun me(): Pair<String, String> {
        val (_, j) = get("/me")
        val id = j["id"].str ?: error("Spotify: нет id пользователя")
        return id to (j["display_name"].str ?: id)
    }

    override suspend fun recentlyPlayed(afterMs: Long?): List<RecentPlay> {
        val (_, j) = get("/me/player/recently-played", "limit" to 50, "after" to afterMs)
        return j["items"].list.mapNotNull { item ->
            val track = parseTrack(item["track"]) ?: return@mapNotNull null
            RecentPlay(track, parseIso(item["played_at"].str ?: return@mapNotNull null), item["context"]["uri"].str, item["context"]["type"].str)
        }
    }

    override suspend fun currentlyPlaying(): NowPlaying? {
        val (status, j) = get("/me/player/currently-playing")
        if (status == HttpStatusCode.NoContent) return null
        return NowPlaying(
            track = parseTrack(j["item"]),
            isPlaying = j["is_playing"].bool ?: false,
            progressMs = j["progress_ms"].long ?: 0,
            contextUri = j["context"]["uri"].str,
            contextType = j["context"]["type"].str,
        )
    }

    override suspend fun artist(id: String): SpotifyArtistDetails {
        val (_, j) = get("/artists/$id")
        return SpotifyArtistDetails(
            id = id,
            name = j["name"].str ?: id,
            imageUrl = j["images"].list.firstOrNull()?.get("url").str,
            genres = j["genres"].list.mapNotNull { it.str },
        )
    }

    override suspend fun playlistName(id: String): String? = get("/playlists/$id", "fields" to "name").second["name"].str

    override suspend fun track(id: String): SpotifyTrack? = try {
        parseTrack(get("/tracks/$id").second)
    } catch (e: app.yearbook.net.HttpStatusException) {
        if (e.status == 404 || e.status == 400) null else throw e
    }

    /** Совпасть должны и название, и исполнитель: первый ответ поиска бывает кавером или караоке. */
    override suspend fun findTrack(title: String, artist: String): SpotifyTrack? {
        fun key(s: String) = TitleReader.key(TitleReader.clean(s))
        val (_, j) = get("/search", "type" to "track", "limit" to 10, "q" to "track:${title.replace(':', ' ')} artist:${artist.replace(':', ' ')}")
        return j["tracks"]["items"].list.mapNotNull(::parseTrack).firstOrNull { t ->
            key(t.name) == key(title) && t.artists.any { TitleReader.key(it.name) == TitleReader.key(artist) }
        }
    }

    private fun parseTrack(t: JsonElement?): SpotifyTrack? {
        if (t == null || t["type"].str == "episode") return null
        val album = t["album"]
        return SpotifyTrack(
            id = t["id"].str ?: return null,
            name = t["name"].str ?: return null,
            durationMs = t["duration_ms"].long ?: 0,
            explicit = t["explicit"].bool ?: false,
            isrc = t["external_ids"]["isrc"].str,
            album = album["id"].str?.let { id ->
                SpotifyAlbum(id, album["name"].str ?: "", album["album_type"].str, album["release_date"].str, album["images"].list.firstOrNull()?.get("url").str)
            },
            artists = t["artists"].list.mapNotNull { a -> a["id"].str?.let { SpotifyArtistRef(it, a["name"].str ?: it) } },
        )
    }

    companion object {
        const val BASE = "https://api.spotify.com/v1"

        /** "2026-12-08T18:30:12.345Z" → epoch ms (без зависимости от kotlinx-datetime в горячем пути). */
        fun parseIso(s: String): Long = kotlin.time.Instant.parse(s).toEpochMilliseconds()
    }
}
