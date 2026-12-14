package app.yearbook.analytics

import app.yearbook.sql.SqlPort

/**
 * Совпадение по подстроке без учёта регистра и «ё»; каждое слово запроса ищется отдельно.
 * В SQL так искать нельзя: `lower()` и `LIKE` в SQLite меняют регистр только у латиницы.
 */
fun textMatches(text: String, query: String): Boolean {
    if (query.isBlank()) return true
    fun n(s: String) = s.lowercase().replace('ё', 'е')
    val t = n(text)
    return n(query.trim()).split(' ').filter { it.isNotBlank() }.all { it in t }
}

/** Вся прослушанная музыка за всё время: поиск идёт по ней, а не по топам периода. */
class MusicLibrary(val artists: List<Entry>, val tracks: List<Entry>, val albums: List<Entry>) {
    /** [by] — исполнители трека или альбома; искать можно и по ним. */
    data class Entry(val item: Ranked, val by: String = "") {
        val title: String get() = if (by.isEmpty()) item.name else "${item.name} — $by"
    }

    /** Совпавшее целиком, без ограничения числа; по убыванию времени. */
    fun search(query: String): MusicLibrary {
        fun List<Entry>.found() = filter { textMatches(it.title, query) }
        return MusicLibrary(artists.found(), tracks.found(), albums.found())
    }

    companion object {
        fun load(sql: SqlPort): MusicLibrary {
            class Link(val trackId: String, val artistId: String, val name: String, val image: String?)
            class Track(val id: String, val name: String, val albumId: String?, val album: String?, val image: String?, val ms: Long, val count: Int)

            val links = sql.query(
                "SELECT ta.track_id, a.id, a.name, a.image_url FROM track_artist ta JOIN artist a ON a.id = ta.artist_id WHERE ta.is_deleted = 0 ORDER BY ta.position",
            ) { Link(it.string(0)!!, it.string(1)!!, it.string(2)!!, it.string(3)) }.groupBy { it.trackId }
            val tracks = sql.query(
                """
                SELECT t.id, t.name, al.id, al.name, al.image_url, SUM(p.ms_played), COUNT(*)
                FROM music_play p JOIN track t ON t.id = p.track_id LEFT JOIN album al ON al.id = t.album_id
                GROUP BY t.id
                """.trimIndent(),
            ) { Track(it.string(0)!!, it.string(1)!!, it.string(2), it.string(3), it.string(4), it.long(5) ?: 0, (it.long(6) ?: 0).toInt()) }

            fun names(list: List<Track>) = list.flatMap { links[it.id].orEmpty() }.map { it.name }.distinct().joinToString(", ")
            fun List<Entry>.sorted() = sortedByDescending { it.item.valueMs }
            return MusicLibrary(
                artists = tracks.flatMap { t -> links[t.id].orEmpty().map { it to t } }.groupBy { it.first.artistId }.map { (id, p) ->
                    val a = p.first().first
                    Entry(Ranked(id, a.name, a.image, p.sumOf { it.second.ms }, p.sumOf { it.second.count }))
                }.sorted(),
                tracks = tracks.map { Entry(Ranked(it.id, it.name, it.image, it.ms, it.count), names(listOf(it))) }.sorted(),
                albums = tracks.filter { it.albumId != null }.groupBy { it.albumId!! }.map { (id, l) ->
                    Entry(Ranked(id, l.first().album.orEmpty(), l.first().image, l.sumOf { it.ms }, l.sumOf { it.count }), names(l))
                }.sorted(),
            )
        }
    }
}
