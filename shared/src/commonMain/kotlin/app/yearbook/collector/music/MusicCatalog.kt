package app.yearbook.collector.music

import app.yearbook.collector.metadata.MetaCache
import app.yearbook.collector.youtube.TrackCandidate
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import app.yearbook.net.bool
import app.yearbook.net.double
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

data class ExtAlbum(val title: String, val coverUrl: String?, val releaseDate: String?, val type: String, val url: String?, val deezerId: Long)
data class ExtTrack(val title: String, val album: String?, val coverUrl: String?, val durationSec: Int, val url: String?)
data class BandMember(val name: String, val from: String?, val to: String?)

/** Исполнитель по открытым каталогам: Deezer (фото, альбомы, топ-треки), MusicBrainz (годы, состав), Википедия (описание). */
data class ArtistInfo(
    val name: String,
    val imageUrl: String?,
    val fans: Long?,
    val isGroup: Boolean?,
    val area: String?,
    val beginYear: String?,
    val endYear: String?,
    val disambiguation: String?,
    val members: List<BandMember>,
    val memberOf: List<String>,
    val genres: List<Pair<String, Int>>,
    val summary: String?,
    val wikiUrl: String?,
    val albums: List<ExtAlbum>,
    val topTracks: List<ExtTrack>,
    val deezerUrl: String?,
)

data class TrackInfo(
    val title: String,
    val album: String?,
    val albumType: String?,
    val coverUrl: String?,
    val releaseDate: String?,
    val bpm: Double?,
    val genres: List<String>,
    val label: String?,
    val contributors: List<String>,
    val explicit: Boolean,
    val deezerUrl: String?,
    val deezerAlbumId: Long?,
)

data class AlbumInfo(val title: String, val coverUrl: String?, val releaseDate: String?, val type: String?, val label: String?, val genres: List<String>, val tracks: List<ExtTrack>, val url: String?)

data class Lyrics(val plain: String?, val synced: String?, val instrumental: Boolean) {
    /** Строки синхронизированного текста «[мм:сс.хх] строка» → (мс, строка). */
    val timed: List<Pair<Long, String>> by lazy {
        synced.orEmpty().lines().mapNotNull { l ->
            val m = Regex("""^\[(\d+):(\d+(?:\.\d+)?)]\s?(.*)$""").find(l) ?: return@mapNotNull null
            ((m.groupValues[1].toLong() * 60_000) + (m.groupValues[2].toDouble() * 1000).toLong()) to m.groupValues[3]
        }
    }
}

/**
 * Музыкальные каталоги без ключей. Всё кэшируется в metadata_cache (тексты — на месяц), поэтому повторное
 * открытие страницы не ходит в сеть. MusicBrainz просит не чаще 1 запроса в секунду — запросы к нему разнесены.
 */
class MusicCatalog(private val http: HttpClient, private val cache: MetaCache) {

    private companion object {
        /** Больше трёх — уже частности, по которым в жанр попадёт что угодно. */
        const val GENRES_PER_ARTIST = 3
    }

    private suspend fun fetch(url: String, vararg params: Pair<String, Any?>): JsonElement? {
        suspend fun once() = http.get(url) {
            params.forEach { (k, v) -> if (v != null) parameter(k, v) }
            // Иначе Deezer называет жанры на языке страны, через которую идёт соединение.
            header("Accept-Language", "en")
        }
        var r = once()
        // MusicBrainz под нагрузкой отвечает 503 через раз — это «спросите чуть позже», а не отказ.
        repeat(2) { if (r.status == HttpStatusCode.ServiceUnavailable) { delay(1_500); r = once() } }
        if (r.status == HttpStatusCode.NotFound) return null
        if (r.status.value !in 200..299) error("${r.status.value} ${url.substringAfter("://").substringBefore('/')}")
        return Json.parseToJsonElement(r.bodyAsText())
    }

    private suspend fun deezer(path: String, vararg params: Pair<String, Any?>): JsonElement? =
        cache.json("deezer", path + params.joinToString("") { "|${it.first}=${it.second}" }) {
            fetch("https://api.deezer.com$path", *params)?.takeIf { it["error"] == null }
        }

    private fun same(a: String, b: String) = a.lowercase().filter { it.isLetterOrDigit() } == b.lowercase().filter { it.isLetterOrDigit() }

    /**
     * Исполнитель Deezer по ISRC своих треков: кто чаще всех среди авторов этих треков, тот и нужен.
     * По имени ошибается: «MUKKA» из Spotify в Deezer записан как «МУККА», а поиск по имени находит другого.
     */
    private suspend fun deezerArtistByIsrc(name: String, isrcs: List<String>): Long? {
        val votes = mutableMapOf<Long, Int>()
        val names = mutableMapOf<Long, String>()
        for (isrc in isrcs.distinct().take(4)) {
            val t = runCatching { deezer("/track/isrc:$isrc") }.getOrNull() ?: continue
            t["contributors"].list.ifEmpty { listOf(t["artist"]) }
                .mapNotNull { p -> p["id"].long?.also { names[it] = p["name"].str.orEmpty() } }.distinct()
                .forEach { votes[it] = (votes[it] ?: 0) + 1 }
        }
        return votes.entries.sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenByDescending { same(names[it.key].orEmpty(), name) })
            .firstOrNull()?.key
    }

    /** [spotifyId] и [isrcs] (ISRC своих треков исполнителя) нужны, чтобы не перепутать тёзок. */
    suspend fun artist(name: String, spotifyId: String? = null, isrcs: List<String> = emptyList()): ArtistInfo {
        val dz = deezerArtistByIsrc(name, isrcs)?.let { deezer("/artist/$it") }
            ?: deezer("/search/artist", "q" to name, "limit" to 10)?.get("data").list
                .let { list -> list.filter { same(it["name"].str.orEmpty(), name) }.maxByOrNull { it["nb_fan"].long ?: 0 } ?: list.firstOrNull() }
        val dzId = dz?.get("id").long
        val albums = dzId?.let { id ->
            deezer("/artist/$id/albums", "limit" to 100)?.get("data").list.map {
                ExtAlbum(
                    it["title"].str.orEmpty(), it["cover_medium"].str, it["release_date"].str,
                    when (it["record_type"].str) { "single" -> "Сингл"; "ep" -> "EP"; "compile" -> "Сборник"; else -> "Альбом" },
                    it["link"].str, it["id"].long ?: 0,
                )
            }.sortedByDescending { it.releaseDate }
        }.orEmpty()
        val top = dzId?.let { id ->
            deezer("/artist/$id/top", "limit" to 10)?.get("data").list.map {
                ExtTrack(it["title"].str.orEmpty(), it["album"]["title"].str, it["album"]["cover_medium"].str, it["duration"].long?.toInt() ?: 0, it["link"].str)
            }
        }.orEmpty()
        val mb = runCatching { musicBrainz(name, spotifyId, isrcs) }.getOrNull()
        val wiki = mb?.wikidata?.let { runCatching { wikipedia(it) }.getOrNull() }
        return ArtistInfo(
            name = dz?.get("name").str ?: name,
            imageUrl = dz?.get("picture_xl").str ?: dz?.get("picture_big").str,
            fans = dz?.get("nb_fan").long,
            isGroup = mb?.type?.let { it == "Group" || it == "Orchestra" || it == "Choir" },
            area = mb?.area,
            beginYear = mb?.begin?.take(4),
            endYear = mb?.end?.take(4),
            disambiguation = mb?.disambiguation,
            members = mb?.members.orEmpty(),
            memberOf = mb?.memberOf.orEmpty(),
            genres = mb?.genres.orEmpty(),
            summary = wiki?.first,
            wikiUrl = wiki?.second,
            albums = albums,
            topTracks = top,
            deezerUrl = dz?.get("link").str,
        )
    }

    /**
     * Главные жанры исполнителя: MusicBrainz (голоса слушателей, подробно), а если его там нет — жанр альбома в Deezer.
     * MusicBrainz перегружен — ошибка уходит наружу: лучше спросить позже, чем навсегда записать общее «Rock».
     */
    suspend fun genres(name: String, spotifyId: String?, isrcs: List<String>): List<String> {
        delay(1_100) // правило MusicBrainz: не чаще раза в секунду
        val mb = runCatching { musicBrainz(name, spotifyId, isrcs) }
        currentCoroutineContext().ensureActive()
        mb.exceptionOrNull()?.let { if (it.message?.startsWith("503") == true) throw it }
        mb.getOrNull()?.takeIf { !it.onlyTags }?.genres?.take(GENRES_PER_ARTIST)?.map { it.first }?.takeIf { it.isNotEmpty() }?.let { return it }
        val album = isrcs.firstOrNull()?.let { deezer("/track/isrc:$it") }?.get("album")?.get("id").long
            ?: return mb.getOrThrow().let { emptyList() }
        return deezer("/album/$album")?.get("genres")?.get("data").list.mapNotNull { it["name"].str }.take(GENRES_PER_ARTIST)
    }

    private class Mb(
        val type: String?, val area: String?, val begin: String?, val end: String?, val disambiguation: String?,
        val members: List<BandMember>, val memberOf: List<String>, val genres: List<Pair<String, Int>>, val wikidata: String?,
        /** Вместо жанров — свободные метки: среди них бывает что угодно, в статистику их не берём. */
        val onlyTags: Boolean,
    )

    /** Артист MusicBrainz: по ссылке на Spotify, затем по ISRC трека и только потом по точному имени. */
    private suspend fun musicBrainzId(name: String, spotifyId: String?, isrcs: List<String>): String? {
        spotifyId?.let { sid ->
            cache.json("musicbrainz", "spotify:$sid", MetaCache.MONTH) {
                fetch("https://musicbrainz.org/ws/2/url", "resource" to "https://open.spotify.com/artist/$sid", "inc" to "artist-rels", "fmt" to "json")
            }?.get("relations").list.firstNotNullOfOrNull { it["artist"]["id"].str }?.let { return it }
        }
        for (isrc in isrcs.take(2)) {
            val credits = cache.json("musicbrainz", "isrc:$isrc", MetaCache.MONTH) {
                delay(1_100)
                fetch("https://musicbrainz.org/ws/2/isrc/$isrc", "inc" to "artist-credits", "fmt" to "json")
            }?.get("recordings").list.flatMap { it["artist-credit"].list }
            val hit = credits.firstOrNull { same(it["name"].str.orEmpty(), name) || same(it["artist"]["name"].str.orEmpty(), name) }
                ?: credits.distinctBy { it["artist"]["id"].str }.singleOrNull()
            hit?.get("artist")?.get("id").str?.let { return it }
        }
        val search = cache.json("musicbrainz", "search:$name", MetaCache.MONTH) {
            fetch("https://musicbrainz.org/ws/2/artist", "query" to "artist:\"$name\"", "fmt" to "json", "limit" to 3)
        }
        // По имени — только точное совпадение: лучше без справки, чем справка о тёзке.
        return search?.get("artists").list.firstOrNull { same(it["name"].str.orEmpty(), name) }?.get("id").str
    }

    private suspend fun musicBrainz(name: String, spotifyId: String?, isrcs: List<String>): Mb? {
        val id = musicBrainzId(name, spotifyId, isrcs) ?: return null
        val full = cache.json("musicbrainz", "artist:$id", MetaCache.MONTH) {
            delay(1_100) // правило MusicBrainz: не чаще раза в секунду
            fetch("https://musicbrainz.org/ws/2/artist/$id", "inc" to "artist-rels+url-rels+genres+tags", "fmt" to "json")
        } ?: return null
        val rels = full["relations"].list
        val members = rels.filter { it["type"].str == "member of band" && it["direction"].str == "backward" }
            .map { BandMember(it["artist"]["name"].str.orEmpty(), it["begin"].str?.take(4), it["end"].str?.take(4)) }
            .distinctBy { it.name }
        val memberOf = rels.filter { it["type"].str == "member of band" && it["direction"].str == "forward" }
            .mapNotNull { it["artist"]["name"].str }.distinct()
        val wikidata = rels.firstOrNull { it["type"].str == "wikidata" }?.get("url")?.get("resource").str?.substringAfterLast('/')
        val genres = (full["genres"].list.ifEmpty { full["tags"].list })
            .mapNotNull { g -> g["name"].str?.let { it to (g["count"].long?.toInt() ?: 1) } }
            .sortedByDescending { it.second }.take(8)
        return Mb(
            full["type"].str, full["area"]["name"].str ?: full["country"].str,
            full["life-span"]["begin"].str, full["life-span"]["end"].str, full["disambiguation"].str?.ifBlank { null },
            members, memberOf, genres, wikidata, onlyTags = full["genres"].list.isEmpty(),
        )
    }

    /** Краткое описание из Википедии: сначала русская статья, иначе английская. */
    private suspend fun wikipedia(qid: String): Pair<String, String>? {
        val entity = cache.json("wikidata", qid, MetaCache.MONTH) {
            fetch("https://www.wikidata.org/wiki/Special:EntityData/$qid.json")
        } ?: return null
        val links = entity["entities"][qid]["sitelinks"]
        for (lang in listOf("ru", "en")) {
            val title = links["${lang}wiki"]["title"].str ?: continue
            val summary = cache.json("wikipedia", "$lang:$title", MetaCache.MONTH) {
                fetch("https://$lang.wikipedia.org/api/rest_v1/page/summary/${title.replace(' ', '_').encodeURLPathPart()}")
            } ?: continue
            val text = summary["extract"].str ?: continue
            return text to (summary["content_urls"]["desktop"]["page"].str ?: "https://$lang.wikipedia.org/wiki/$title")
        }
        return null
    }

    data class DeezerArtist(val id: Long?, val name: String, val imageUrl: String?)
    data class DeezerTrack(val artists: List<DeezerArtist>, val albumId: Long?, val releaseDate: String?)

    /** Поиск треков для сопоставления с YouTube Music. */
    suspend fun searchTracks(query: String): List<TrackCandidate> =
        deezer("/search/track", "q" to query, "limit" to 50)?.get("data").list.mapNotNull { t ->
            TrackCandidate(
                title = t["title"].str ?: return@mapNotNull null, artists = listOf(t["artist"]["name"].str ?: return@mapNotNull null),
                durationSec = t["duration"].long?.toInt() ?: 0, album = t["album"]["title"].str, coverUrl = t["album"]["cover_medium"].str,
                isrc = t["isrc"].str, deezerId = t["id"].long ?: return@mapNotNull null, rank = t["rank"].long ?: 0,
            )
        }

    /** Все исполнители трека (в поиске есть только основной). */
    suspend fun trackDetails(id: Long): DeezerTrack? = deezer("/track/$id")?.let { t ->
        DeezerTrack(
            t["contributors"].list.ifEmpty { listOf(t["artist"]) }.mapNotNull { a -> a["name"].str?.let { DeezerArtist(a["id"].long, it, a["picture_big"].str) } }.distinctBy { it.id },
            t["album"]["id"].long, t["release_date"].str,
        )
    }

    /** [isrc] — точный код записи; без него поиск по исполнителю и названию. */
    suspend fun track(artist: String, title: String, isrc: String? = null): TrackInfo? {
        val exact = isrc?.let { runCatching { deezer("/track/isrc:$it") }.getOrNull() }
        val t = exact ?: run {
            val hit = deezer("/search/track", "q" to "artist:\"$artist\" track:\"$title\"", "limit" to 5)?.get("data").list.let { l ->
                l.firstOrNull { same(it["title"].str.orEmpty(), title) && same(it["artist"]["name"].str.orEmpty(), artist) }
                    ?: l.firstOrNull { same(it["title"].str.orEmpty(), title) } ?: l.firstOrNull()
            } ?: return null
            deezer("/track/${hit["id"].long ?: return null}") ?: hit
        }
        val albumId = t["album"]["id"].long
        val album = albumId?.let { deezer("/album/$it") }
        return TrackInfo(
            title = t["title"].str ?: title,
            album = t["album"]["title"].str,
            albumType = album?.get("record_type").str?.let { when (it) { "single" -> "Сингл"; "ep" -> "EP"; "compile" -> "Сборник"; else -> "Альбом" } },
            coverUrl = t["album"]["cover_xl"].str ?: t["album"]["cover_big"].str,
            releaseDate = t["release_date"].str ?: album?.get("release_date").str,
            bpm = t["bpm"].double?.takeIf { it > 0 },
            genres = album?.get("genres")?.get("data").list.mapNotNull { it["name"].str },
            label = album?.get("label").str,
            contributors = t["contributors"].list.mapNotNull { it["name"].str }.distinct(),
            explicit = t["explicit_lyrics"].bool ?: false,
            deezerUrl = t["link"].str,
            deezerAlbumId = albumId,
        )
    }

    /** [isrc] — любой трек альбома: по нему альбом находится точно. */
    suspend fun album(artist: String, title: String, deezerId: Long? = null, isrc: String? = null): AlbumInfo? {
        val viaTrack = isrc?.let { runCatching { deezer("/track/isrc:$it") }.getOrNull() }?.get("album")
        val id = deezerId ?: viaTrack?.takeIf { same(it["title"].str.orEmpty(), title) }?.get("id").long
            ?: deezer("/search/album", "q" to "artist:\"$artist\" album:\"$title\"", "limit" to 5)?.get("data").list.let { l ->
                l.firstOrNull { same(it["title"].str.orEmpty(), title) && same(it["artist"]["name"].str.orEmpty(), artist) }
                    ?: l.firstOrNull { same(it["title"].str.orEmpty(), title) }
            }?.get("id").long ?: viaTrack?.get("id").long ?: return null
        val a = deezer("/album/$id") ?: return null
        return AlbumInfo(
            a["title"].str ?: title, a["cover_xl"].str ?: a["cover_big"].str, a["release_date"].str,
            a["record_type"].str?.let { when (it) { "single" -> "Сингл"; "ep" -> "EP"; "compile" -> "Сборник"; else -> "Альбом" } },
            a["label"].str, a["genres"]["data"].list.mapNotNull { it["name"].str },
            a["tracks"]["data"].list.map { ExtTrack(it["title"].str.orEmpty(), a["title"].str, null, it["duration"].long?.toInt() ?: 0, it["link"].str) },
            a["link"].str,
        )
    }

    /** Текст песни из LRCLIB (открытая база, есть синхронизированные с музыкой тексты). */
    suspend fun lyrics(artist: String, title: String, album: String?, durationSec: Int?): Lyrics? {
        val j = cache.json("lrclib", "$artist|$title", MetaCache.MONTH) {
            fetch(
                "https://lrclib.net/api/get", "artist_name" to artist, "track_name" to title,
                "album_name" to album, "duration" to durationSec?.takeIf { it > 0 },
            ) ?: fetch("https://lrclib.net/api/search", "artist_name" to artist, "track_name" to title).list.firstOrNull()
        } ?: return null
        return Lyrics(j["plainLyrics"].str, j["syncedLyrics"].str, j["instrumental"].bool ?: false)
    }

    /**
     * Перевод текста (бесплатная конечная точка Google Translate, без ключа). Строки сохраняются,
     * длинный текст режется на куски. Результат кэшируется по [key].
     */
    suspend fun translate(key: String, text: String, target: String = "ru"): String {
        val cached = cache.json("translate", "$target|$key", MetaCache.MONTH) {
            val chunks = mutableListOf(StringBuilder())
            text.lines().forEach { l -> if (chunks.last().length + l.length > 1500) chunks += StringBuilder(); chunks.last().append(l).append('\n') }
            val out = StringBuilder()
            for (c in chunks) {
                val j = fetch(
                    "https://translate.googleapis.com/translate_a/single",
                    "client" to "gtx", "sl" to "auto", "tl" to target, "dt" to "t", "q" to c.toString(),
                ) ?: error("перевод недоступен")
                out.append(j[0].list.joinToString("") { it[0].str.orEmpty() })
            }
            kotlinx.serialization.json.JsonPrimitive(out.toString().trimEnd())
        }
        return cached.str ?: error("перевод недоступен")
    }
}
