package app.yearbook.collector.youtube

/** Что известно о прослушивании: название вкладки или из медиаплеера, автор (канал), альбом, длины. */
data class Heard(
    val title: String,
    val artist: String? = null,
    val album: String? = null,
    /** Точная длина трека из медиаплеера. */
    val trackSec: Int? = null,
    /** Сколько слушали каждый раз: у дослушанного до конца трека это почти его длина. */
    val listenedSec: List<Int> = emptyList(),
)

/** Трек, с которым можно сопоставить: из своей истории ([trackId]) или из каталога Deezer ([deezerId]). */
data class TrackCandidate(
    val title: String,
    val artists: List<String>,
    val durationSec: Int,
    val album: String? = null,
    val coverUrl: String? = null,
    val isrc: String? = null,
    val trackId: String? = null,
    val deezerId: Long? = null,
    val rank: Long = 0,
)

sealed interface MatchResult {
    data class Found(val track: TrackCandidate) : MatchResult
    /** Название подходит нескольким песням — выбирает пользователь. */
    data object Unsure : MatchResult
    data object None : MatchResult
}

/** Одно из прочтений названия: «A - B» бывает и «артист — песня», и «название — перевод». */
data class Reading(val title: String, val artist: String?)

object TitleReader {
    private val NOISE = listOf(
        "official", "video", "audio", "lyric", "lyrics", "visualizer", "visualiser", "mv", "m/v", "hd", "hq", "4k", "prod", "feat", "ft", "with", "clip",
        "клип", "текст", "премьера", "remaster", "remastered", "explicit", "topic", "歌詞", "公式",
    )
    private val BRACKETS = Regex("""\s*[(\[【「『（]([^()\[\]【】「」『』（）]*)[)\]】」』）]""")
    private val TAIL = Regex("""(?i)\s*[-–—|/]?\s*(official\s+)?(music|lyrics?)\s+video\s*$|\s+official\s+(video|audio)\s*$|\s+m/?v\s*$""")
    private val FEAT = Regex("""(?i)\s+(feat\.?|ft\.?|featuring)\s+.*$""")
    private val SPLIT = Regex("""\s+[-–—|]\s+|\s+/\s+""")
    private val ARTISTS = Regex("""(?i)\s*(?:,|&|/|;|、|・| x | и | and |\bfeat\.?|\bft\.?|\bfeaturing\b)\s*""")

    /** Буквы и цифры без регистра; полноширинные «Ｗ» приводятся к обычным. */
    fun key(text: String): String {
        val half = text.map { c -> if (c in '！'..'～') (c.code - 0xFEE0).toChar() else c }.joinToString("")
        return half.lowercase().replace('ё', 'е').filter { it.isLetterOrDigit() }.ifEmpty { half.trim().lowercase() }
    }

    private fun isNoise(inner: String): Boolean {
        val words = inner.lowercase().split(' ', '.', ',', ':').filter { it.isNotBlank() }
        return words.any { it in NOISE }
    }

    /** Без «(Official Video)», «[MV]», «feat. …», «(Remastered 2011)»; ремиксы и концертные версии остаются собой. */
    fun clean(title: String): String {
        val s = BRACKETS.replace(title) { m -> if (isNoise(m.groupValues[1])) "" else m.value }
        val remastered = Regex("""(?i)\s+-\s+(\d{4}\s+)?remaster(ed)?(\s+\d{4})?(\s+version)?\s*$""").replace(s, "")
        return FEAT.replace(TAIL.replace(remastered, ""), "").trim().ifEmpty { title.trim() }
    }

    fun artists(text: String): List<String> =
        (listOf(text) + text.split(ARTISTS)).map { it.trim().removeSuffix(" - Topic").removeSuffix("VEVO").trim() }.filter { it.isNotBlank() }.distinct()

    fun read(title: String, artist: String?): List<Reading> {
        val full = clean(title)
        val out = mutableListOf(Reading(full, artist))
        // Пояснение в скобках вроде «(Fight Song)» или «（TVアニメ…OP）» в каталоге часто отсутствует.
        BRACKETS.replace(full, "").trim().takeIf { it.isNotEmpty() && it != full }?.let { bare -> if (!changesSong(full)) out += Reading(bare, artist) }
        val parts = full.split(SPLIT).map { clean(it) }.filter { it.isNotBlank() }
        if (parts.size >= 2) {
            for (p in parts.take(3)) out += Reading(p, artist)
            if (artist == null) for ((a, t) in listOf(parts[0] to parts[1], parts[1] to parts[0])) {
                out += Reading(t, a)
                BRACKETS.replace(t, "").trim().takeIf { it.isNotEmpty() && it != t && !changesSong(t) }?.let { out += Reading(it, a) }
            }
        }
        return out.distinct()
    }

    private val VERSIONS = listOf(
        "karaoke", "カラオケ", "караоке", "instrumental", "минус", "cover", "кавер", "tribute", "originally performed", "原曲", "オルゴール", "music box", "8-bit", "8 bit",
        "ピアノカバー", "歌ってみた", "remix", "ремикс", "live", "ライブ", "acoustic", "sped up", "slowed", "nightcore", "reverb", "made famous", "in the style",
    )

    /** Переделка песни (ремикс, кавер, караоке…) — не то же, что сама песня. */
    fun versions(title: String): Set<String> {
        val t = title.lowercase()
        return VERSIONS.filterTo(mutableSetOf()) { v -> if (v.all { it in 'a'..'z' }) Regex("\\b$v\\b").containsMatchIn(t) else v in t }
    }

    private fun changesSong(title: String) = versions(title).isNotEmpty()
}

object TrackMatcher {
    /** Насколько длина может отличаться от прослушанного: снимок раз в 10 с, загрузка, концовка. */
    private const val SHORTER = 20
    private const val LONGER = 12
    private const val POPULAR = 200_000L

    /**
     * Выбор трека. [known] — ключи исполнителей из своей истории: из тёзок вероятнее тот, кого уже слушали.
     * Без автора совпадения одного названия мало: нужна ещё подходящая длина, а спорное остаётся пользователю.
     */
    fun match(heard: Heard, candidates: List<TrackCandidate>, known: Set<String> = emptySet()): MatchResult {
        val sourceVersions = TitleReader.versions(heard.title)
        val fits = candidates.filter { TitleReader.versions(it.title + " " + it.album.orEmpty()).let { v -> v.isEmpty() || v == sourceVersions || sourceVersions.containsAll(v) } }
            .filter { c -> sourceVersions.isEmpty() || TitleReader.versions(c.title).containsAll(sourceVersions) }
        val readings = TitleReader.read(heard.title, heard.artist)
        val byTitle = fits.mapNotNull { c ->
            val keys = TitleReader.read(c.title, c.artists.firstOrNull()).take(2).map { TitleReader.key(it.title) }.toSet() + TitleReader.key(c.title)
            readings.filter { TitleReader.key(it.title) in keys }.takeIf { it.isNotEmpty() }?.let { c to it }
        }
        if (byTitle.isEmpty()) return MatchResult.None

        val withArtist = byTitle.filter { (c, rs) -> rs.any { r -> r.artist != null && sameArtist(r.artist, c) } }.map { it.first }
            .filter { heard.trackSec == null || kotlin.math.abs(it.durationSec - heard.trackSec) <= 15 }
        best(heard, withArtist)?.let { return MatchResult.Found(it) }
        // Автор известен, но в каталоге такой песни у него нет: подставлять тёзку нельзя.
        if (heard.artist != null) return MatchResult.Unsure

        val timed = byTitle.map { it.first }.filter { lengthFits(heard, it) }
        if (timed.isEmpty()) return MatchResult.Unsure
        val mine = timed.filter { c -> c.trackId != null || c.artists.any { TitleReader.key(it) in known } }
        if (mine.isNotEmpty() && mine.map { TitleReader.key(it.artists.firstOrNull().orEmpty()) }.distinct().size == 1) {
            return MatchResult.Found(best(heard, mine)!!)
        }
        // Точное название целиком сильнее совпадения одной его части.
        val exact = timed.filter { TitleReader.key(it.title) == TitleReader.key(heard.title) }
        val pool = exact.ifEmpty { timed }
        val perArtist = pool.groupBy { TitleReader.key(it.artists.firstOrNull().orEmpty()) }.values.map { l -> l.maxBy { it.rank } }.sortedByDescending { it.rank }
        val top = perArtist.first()
        val second = perArtist.getOrNull(1)?.rank ?: 0
        return if (top.rank >= POPULAR && top.rank >= second * 5) MatchResult.Found(top) else MatchResult.Unsure
    }

    private fun best(heard: Heard, list: List<TrackCandidate>): TrackCandidate? = list.sortedWith(
        compareByDescending<TrackCandidate> { it.trackId != null }
            .thenByDescending { heard.album != null && it.album != null && TitleReader.key(it.album) == TitleReader.key(heard.album) }
            .thenBy { c -> heard.trackSec?.let { kotlin.math.abs(it - c.durationSec) } ?: 0 }
            .thenByDescending { it.rank },
    ).firstOrNull()

    private fun sameArtist(artist: String, c: TrackCandidate): Boolean {
        val a = TitleReader.artists(artist).map(TitleReader::key)
        return c.artists.flatMap(TitleReader::artists).any { TitleReader.key(it) in a }
    }

    private fun lengthFits(heard: Heard, c: TrackCandidate): Boolean =
        if (heard.trackSec != null) kotlin.math.abs(heard.trackSec - c.durationSec) <= 3
        else heard.listenedSec.any { it in (c.durationSec - LONGER)..(c.durationSec + SHORTER) }
}
