package app.yearbook.ui

/** Подсказки сканера приложений: что похоже на читалку манги/комиксов. */
object AppHints {
    private val mangaWords = listOf(
        "manga", "манга", "manhwa", "webtoon", "comic", "комикс", "tachiyomi", "mihon", "kotatsu", "komikku",
        "hakuneko", "houdoku", "suwayomi", "tachidesk", "yacreader", "cdisplay", "mangadex", "remanga", "mangalib",
        "kakao", "piccoma", "tapas", "cubari", "aniyomi", "perfect viewer", "perfectviewer",
    )

    fun isManga(id: String, label: String): Boolean {
        val s = (id + " " + label).lowercase()
        return mangaWords.any { it in s }
    }
}
