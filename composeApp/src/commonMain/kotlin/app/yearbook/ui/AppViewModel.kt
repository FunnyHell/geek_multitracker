package app.yearbook.ui

import app.yearbook.log.Log
import app.yearbook.account.ConnectionSync
import app.yearbook.collector.AuthProblem
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.cash.sqldelight.coroutines.asFlow
import app.yearbook.AppGraph
import app.yearbook.ui.theme.Palette
import app.yearbook.ui.theme.ThemeMode
import app.yearbook.analytics.Ranked
import app.yearbook.sql.queryOne
import app.yearbook.domain.MalListStatus
import app.yearbook.domain.MediaKind
import app.yearbook.collector.mal.MalChoice
import app.yearbook.collector.mal.MalListItem
import app.yearbook.collector.mal.MalMergeItem
import app.yearbook.Settings
import app.yearbook.collector.steam.SteamWebApi
import app.yearbook.collector.steam.SteamIdParser
import app.yearbook.ingest.GameKey
import app.yearbook.analytics.ActivityData
import app.yearbook.analytics.Intervals
import app.yearbook.analytics.PeriodStats
import app.yearbook.analytics.StatsCalculator
import app.yearbook.analytics.StoryCard
import app.yearbook.analytics.WrappedBuilder
import app.yearbook.collector.CollectorStatus
import app.yearbook.core.Calendar
import app.yearbook.core.Period
import app.yearbook.core.Ids
import app.yearbook.domain.AppCategory
import app.yearbook.domain.GameMatchKind
import app.yearbook.domain.GamePlatform
import app.yearbook.domain.HabitCategory
import app.yearbook.domain.HabitUnit
import app.yearbook.funfacts.FunFact
import app.yearbook.funfacts.Metrics
import app.yearbook.habits.RunningTimer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Возможности, которые даёт конкретная платформа (десктоп-UI через демон, Android напрямую). */
interface Platform {
    val isDesktop: Boolean
    val collectorStatus: StateFlow<Map<String, CollectorStatus>>
    fun openUrl(url: String)
    fun copyToClipboard(text: String)
    /** Вход в OAuth-провайдер ("spotify", "mal"): браузер + loopback (десктоп) или deep link (Android). */
    suspend fun login(provider: String): Result<Unit>
    /** Android: показать/убрать уведомление таймера; десктоп: обновить меню трея. */
    fun onTimersChanged(running: List<RunningTimer>)
    val hasUsageAccess: Boolean
    fun requestUsageAccess()
    suspend fun syncNow(): String
    /** Ссылка сопряжения этого устройства (сервер синхронизации должен быть запущен). */
    suspend fun pairingLink(): String?
    suspend fun pairWith(uri: String): Result<String>
    fun userFunFactsJson(): String?
    /** Перезапустить коллекторы после изменения настроек. */
    fun reloadCollectors()
    /** SteamID64 аккаунта, входившего в локальный Steam (десктоп); null — если Steam не найден. */
    suspend fun detectSteamId(): String? = null
    /** Установленные приложения для белого списка UsageStats (Android); на десктопе — пусто. */
    suspend fun installedApps(): List<InstalledApp> = emptyList()
    /** Системная цветовая схема (Android 12+ Material You); null — платформа не поддерживает. */
    fun dynamicColors(dark: Boolean): androidx.compose.material3.ColorScheme? = null
    val supportsDynamicColors: Boolean get() = false
    /** ПК: есть фоновый демон со значком в трее — показывать настройки запуска и закрытия. */
    val hasTray: Boolean get() = false
    /** Применить настройку автозапуска (её читает демон). */
    fun applyAutostart() = Unit
    /** ПК: ссылки на историю круток из файлов установленных игр; ошибка — игра есть, а ссылки нет; пусто — игр нет или платформа не умеет. */
    suspend fun findGachaUrls(): Map<app.yearbook.collector.hoyo.HoyoGame, Result<String>> = emptyMap()
    /** Отправить текст другому приложению (Android); на ПК — скопировать. */
    fun shareText(title: String, text: String) = copyToClipboard(text)
    /** Android: доступ к медиасессиям (YouTube). null — не нужен на этой платформе. */
    val hasMediaAccess: Boolean? get() = null
    fun requestMediaAccess() = Unit
    /** Выбрать и прочитать файл (импорт Takeout); null — отмена или не поддерживается. */
    suspend fun pickTextFile(title: String, extension: String): String? = null

    /** Файлы выгрузки (JSON или ZIP, на ПК можно несколько сразу): тексты JSON из них; пустой список — ничего не выбрано. */
    suspend fun pickExport(title: String): List<String> = emptyList()
    /** Папка для копий базы; null — платформа не поддерживает. */
    val backupDir: String? get() = null
    fun deleteFile(path: String) = Unit
    fun openFolder(path: String) = Unit
    /** Цвета темы изменились — ПК красит под них заголовок окна. */
    fun onThemeColors(background: Int, onBackground: Int, dark: Boolean) = Unit
    /** Идущий матч Deadlock по console.log игры (только ПК). */
    val deadlockMatch: StateFlow<app.yearbook.collector.deadlock.DlLogState?> get() = NoMatch
    /** Найден ли console.log Deadlock (null — платформа не умеет). */
    val deadlockLogFound: Boolean? get() = null
    /** Deadlock запущен без -condebug — живой матч не виден. */
    val deadlockNoCondebug: StateFlow<Boolean> get() = NoCondebug
    /** ПК: можно ли поставить эту версию прямо из приложения. */
    fun canInstall(release: app.yearbook.update.AppRelease): Boolean = false
    /** Скачать версию, закрыть приложение и заменить его файлы; вызывать, если [canInstall]. */
    suspend fun installUpdate(release: app.yearbook.update.AppRelease, progress: (Float) -> Unit) = Unit
}

private val NoCondebug = kotlinx.coroutines.flow.MutableStateFlow(false)
private val NoMatch = kotlinx.coroutines.flow.MutableStateFlow<app.yearbook.collector.deadlock.DlLogState?>(null)

/** Сколько находок каждого вида показывает общий поиск. */
private const val SEARCH_LIMIT = 30

/** Найденное общим поиском; [note] — пояснение к виду, у трека и альбома это исполнители. */
data class SearchHit(val entity: Entity, val title: String, val kind: String, val imageUrl: String?, val note: String? = null)

/** Строка сводки «Подключения»: что подключено и когда пришли последние данные. */
data class ConnectionInfo(val name: String, val ok: Boolean, val text: String)

/** Заглушка API для чтения локального списка (сеть не нужна). */
/**
 * Установленное приложение. packageName — имя пакета на Android или "exe:<имя.exe>" на ПК.
 * isGame / isManga — подсказки сканера (системная категория, путь установки, известные читалки).
 */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val isGame: Boolean,
    val isManga: Boolean = false,
    val detail: String? = null,
    /** Не найдено среди установленных, но сейчас запущено (портативные программы, игры со своим лаунчером). */
    val running: Boolean = false,
)

/** Что делать со временем в приложении. */
sealed interface AppAssignment {
    data object None : AppAssignment
    data object Game : AppAssignment
    data class Category(val category: AppCategory) : AppAssignment
    data class Habit(val habitId: String) : AppAssignment
}

data class RuleItem(val id: String, val kind: GameMatchKind, val pattern: String, val title: String?, val titleRegex: String?, val isIgnore: Boolean)

sealed interface PeriodChoice {
    val period: Period
    data class Year(val year: Int, val offset: Int) : PeriodChoice { override val period = Period.year(year, offset) }
    data class Month(val year: Int, val month: Int, val offset: Int) : PeriodChoice { override val period = Period.month(year, month, offset) }

    fun label(): String = when (this) {
        is Year -> "$year год"
        is Month -> "${Fmt.months[month - 1].replaceFirstChar { it.uppercase() }} $year"
    }

    fun previous(): PeriodChoice = when (this) {
        is Year -> Year(year - 1, offset)
        is Month -> if (month == 1) Month(year - 1, 12, offset) else Month(year, month - 1, offset)
    }

    fun next(): PeriodChoice = when (this) {
        is Year -> Year(year + 1, offset)
        is Month -> if (month == 12) Month(year + 1, 1, offset) else Month(year, month + 1, offset)
    }
}

data class Dashboard(
    val choice: PeriodChoice,
    val data: ActivityData,
    val stats: PeriodStats,
    val facts: List<FunFact>,
    val cards: List<StoryCard>,
)

data class HabitItem(
    val id: String, val name: String, val category: HabitCategory, val unit: HabitUnit,
    val colorArgb: Long, val icon: String, val weekMs: Long, val weeklyTargetHours: Double?,
)

data class GameDetail(val id: String, val title: String, val coverUrl: String?, val totalMs: Long, val sessions: Int, val byMonth: List<Pair<Int, Long>>, val sources: Map<String, Long>)

@OptIn(FlowPreview::class)
private const val KEY_THEME = "ui.theme"
private const val KEY_PALETTE = "ui.palette"
private const val KEY_SECTIONS = "ui.sections"
private const val KEY_PHONE_BAR = "ui.phone_bar"
private const val KEY_TILES = "ui.tiles"
private const val KEY_TILES_PHONE = "ui.tiles.phone"

class AppViewModel(val graph: AppGraph, val platform: Platform) : ViewModel() {

    private val todayOffset = graph.clock.utcOffsetMinutes(graph.clock.nowMs())
    private val today = Calendar.localDate(graph.clock.nowMs(), todayOffset)

    val period = MutableStateFlow<PeriodChoice>(PeriodChoice.Year(today.year, todayOffset))
    val dashboard = MutableStateFlow<Dashboard?>(null)
    val timers = MutableStateFlow<List<RunningTimer>>(emptyList())
    val habits = MutableStateFlow<List<HabitItem>>(emptyList())
    val now = MutableStateFlow(graph.clock.nowMs())
    /** Игры за всё время: часы Steam (playtime_forever, включая время до установки) или отслеженное, что больше. */
    val allTimeGames = MutableStateFlow<List<Ranked>>(emptyList())
    val malAnime = MutableStateFlow<List<MalListItem>>(emptyList())
    val malManga = MutableStateFlow<List<MalListItem>>(emptyList())
    /** Самая ранняя активность в БД (UTC ms); null — данных нет. Ограничивает перелистывание периодов. */
    val dataStart = MutableStateFlow<Long?>(null)

    /** Любая синхронизируемая запись меняет change_log — это и есть сигнал «данные изменились». */
    private val dbChanges = graph.database.syncQueries.versionVector().asFlow().map { }.onStart { emit(Unit) }

    private val visible = MutableStateFlow(true)

    /** То же, но только пока окно видно: свёрнутое ничего не пересчитывает, а при возврате берёт последнее состояние. */
    private val visibleChanges = combine(dbChanges, visible) { _, shown -> shown }.filter { it }

    /** Растёт, когда данные изменились (своя запись, сбор, синхронизация): экраны со своими запросами перечитывают их. */
    val dataVersion = MutableStateFlow(0)

    /** Короткое сообщение поверх окна (результат перетаскивания файла и т. п.). */
    val toast = MutableStateFlow<String?>(null)

    /** Запись истории Spotify из выгрузки; возвращает сообщение для пользователя. */
    fun importSpotify(texts: List<String>): String {
        val export = app.yearbook.collector.spotify.SpotifyExport
        check(texts.all(export::looksLike)) { "это не история прослушиваний из выгрузки Spotify" }
        val r = graph.spotifyHistory.import(texts.flatMap(export::parse))
        fun day(ms: Long) = app.yearbook.core.Calendar.localDate(ms, graph.clock.utcOffsetMinutes(ms)).let { "${Fmt.date(it)} ${it.year}" }
        val span = if (r.from != null && r.to != null) " за ${day(r.from!!)} — ${day(r.to!!)}" else ""
        return "Spotify: добавлено прослушиваний — ${Fmt.grouped(r.added.toLong())}$span" + (if (r.known > 0) ", уже было — ${Fmt.grouped(r.known.toLong())}" else "")
    }

    /** Перетащенные в окно файлы: история YouTube из Takeout или выгрузка Spotify. */
    fun importDropped(name: String, read: () -> List<String>) = io {
        toast.value = "Импорт $name…"
        toast.value = runCatching {
            val texts = read()
            if (texts.any(app.yearbook.collector.spotify.SpotifyExport::looksLike)) return@runCatching importSpotify(texts)
            val text = texts.single()
            check("titleUrl" in text || "\"header\"" in text) { "не похоже ни на watch-history.json из Google Takeout, ни на историю Spotify" }
            val n = graph.youtube.importTakeout(text)
            "YouTube: добавлено просмотров — $n"
        }.getOrElse { "$name: ${it.message}" }
    }

    val update = UpdateModel(graph, platform, viewModelScope).also { it.watch() }
    val backups by lazy { app.yearbook.backup.BackupManager(graph.sql, graph.settings, graph.clock, platform::deleteFile) }


    private var timersShown = false

    /** Ошибка чтения показывается сообщением, а не закрывает приложение при каждом запуске. */
    private suspend fun guarded(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            toast.value = "Ошибка: не удалось $what — ${e.message ?: e::class.simpleName}"
        }
    }

    private suspend fun compute(choice: PeriodChoice): Dashboard = withContext(Dispatchers.Default) {
        val data = graph.analytics.load(choice.period)
        val stats = StatsCalculator.compute(data, Calendar.localDate(graph.clock.nowMs(), todayOffset).epochDay)
        // Факты — украшение: ошибка в них (в том числе в своём equivalents.json) не должна прятать статистику.
        val facts = runCatching { graph.funFacts(platform.userFunFactsJson()).evaluate(Metrics.from(stats)) }.getOrDefault(emptyList())
        Dashboard(choice, data, stats, facts, WrappedBuilder.build(choice.label(), stats, facts))
    }

    fun setPeriod(p: PeriodChoice) { if (isAvailable(p)) period.value = p }

    /** Период не раньше первых данных и не в будущем: пустые годы и месяцы не показываем. */
    fun isAvailable(p: PeriodChoice): Boolean {
        if (p.period.start > graph.clock.nowMs()) return false
        val first = dataStart.value ?: return p.period.start <= graph.clock.nowMs() && p.period.end > graph.clock.nowMs()
        return p.period.end > first
    }

    /** Платформа каждой игры (имя GamePlatform). */
    fun gamePlatforms(): Map<String, String> =
        graph.sql.query("SELECT id, platform FROM game WHERE is_deleted = 0 AND merged_into_id IS NULL") { it.string(0)!! to it.string(1)!! }.toMap()

    private fun loadAllTimeGames(): List<Ranked> = graph.sql.query(
        """
        WITH steam AS (
            SELECT COALESCE(g.merged_into_id, g.id) AS gid, MAX(s.playtime_forever_min) * 60000 AS ms
            FROM steam_playtime_snapshot s JOIN game g ON g.id = s.game_id
            WHERE s.is_deleted = 0 GROUP BY s.app_id
        ), steam_by_game AS (SELECT gid, SUM(ms) AS ms FROM steam GROUP BY gid),
        tracked AS (
            SELECT COALESCE(g.merged_into_id, g.id) AS gid, SUM(COALESCE(a.ended_at, ?) - a.started_at) AS ms, COUNT(*) AS n
            FROM activity_session a JOIN game g ON g.id = a.game_id
            WHERE a.is_deleted = 0 GROUP BY gid
        )
        SELECT g.id, g.title, g.cover_url, MAX(COALESCE(st.ms, 0), COALESCE(t.ms, 0)) AS total, COALESCE(t.n, 0)
        FROM game g
        LEFT JOIN steam_by_game st ON st.gid = g.id
        LEFT JOIN tracked t ON t.gid = g.id
        WHERE g.is_deleted = 0 AND g.merged_into_id IS NULL AND g.is_hidden = 0 AND total > 0
        ORDER BY total DESC
        """.trimIndent(),
        listOf(graph.clock.nowMs()),
    ) { Ranked(it.string(0)!!, it.string(1)!!, it.string(2), it.long(3)!!, it.long(4)!!.toInt()) }

    private fun loadDataStart(): Long? = graph.sql.queryOne(
        """
        SELECT MIN(t) FROM (
            SELECT MIN(started_at) AS t FROM activity_session WHERE is_deleted = 0
            UNION ALL SELECT MIN(started_at) FROM spotify_play WHERE is_deleted = 0
            UNION ALL SELECT MIN(mal_updated_at) FROM mal_progress_observation WHERE is_deleted = 0 AND is_baseline = 0
        )
        """.trimIndent(),
    ) { it.long(0) }

    private fun loadMal(kind: MediaKind): List<MalListItem> =
        graph.malListOffline().list(kind)

    val malConnected: Boolean get() = graph.malConnected

    /** Расхождения локального списка с MAL, по которым нужен выбор пользователя. */
    val malMerge = MutableStateFlow<List<MalMergeItem>>(emptyList())

    /** Применить выбор. Ошибка на одном тайтле не мешает остальным; что не удалось, останется в списке. */
    suspend fun malResolve(choices: List<Pair<MalMergeItem, MalChoice>>): String = withContext(Dispatchers.Default) {
        val merge = graph.malMerge()
        val failed = choices.mapNotNull { (item, choice) ->
            runCatching { merge.resolve(item, choice) }.exceptionOrNull()?.let { "${item.here.title}: ${it.message}" }
        }
        refreshMal()
        val done = choices.size - failed.size
        if (failed.isEmpty()) "Готово: " + Fmt.plural(done.toLong(), "тайтл", "тайтла", "тайтлов")
        else "Ошибка: не удалось ${failed.size} из ${choices.size}. ${failed.first()}"
    }

    private fun refreshMal() {
        malAnime.value = loadMal(MediaKind.ANIME)
        malManga.value = loadMal(MediaKind.MANGA)
        malMerge.value = graph.malMerge().pending()
    }

    suspend fun malSetStatus(item: MalListItem, status: MalListStatus): String = withContext(Dispatchers.Default) {
        graph.malList().setStatus(item, status)
        refreshMal()
        "«${item.title}»: статус изменён"
    }

    /** Убрать тайтл, которого нет в MAL, вместе с отметками. */
    suspend fun malRemove(item: MalListItem): String = withContext(Dispatchers.Default) {
        graph.malListOffline().removeLocal(item)
        refreshMal()
        "«${item.title}» убрано из списка"
    }

    /** +1 серия/глава: сразу появляется в статистике, а со входом уходит и в MAL. */
    suspend fun malAddProgress(item: MalListItem, delta: Int = 1): String = withContext(Dispatchers.Default) {
        val service = graph.malList()
        val updated = service.addProgress(item, delta)
        (if (item.kind == MediaKind.ANIME) malAnime else malManga).value = loadMal(item.kind)
        val unit = if (item.kind == MediaKind.ANIME) "серия" else "глава"
        if (updated.status == MalListStatus.COMPLETED && item.status != MalListStatus.COMPLETED) "«${item.title}» завершено"
        else "«${item.title}»: $unit ${updated.progress}${updated.total?.let { " из $it" } ?: ""}"
    }
    /** Указать число серий/глав сразу (в том числе меньше — исправить ошибку). */
    suspend fun malSetProgress(item: MalListItem, value: Int): String = withContext(Dispatchers.Default) {
        val service = graph.malList()
        val updated = service.setProgress(item, value)
        (if (item.kind == MediaKind.ANIME) malAnime else malManga).value = loadMal(item.kind)
        val unit = if (item.kind == MediaKind.ANIME) "серий" else "глав"
        if (updated.status == MalListStatus.COMPLETED && item.status != MalListStatus.COMPLETED) "«${item.title}» завершено"
        else "«${item.title}»: $unit ${updated.progress}${updated.total?.let { " из $it" } ?: ""}"
    }

    /** Меняется после каждой своей оценки — экраны перечитывают оценки. */
    val ratingsVersion = MutableStateFlow(0)

    /** Своя оценка 1–10 (0 — убрать). Только локально и на свои устройства. */
    fun rate(kind: app.yearbook.collector.RatedKind, entityId: String, score: Int) {
        graph.ratings.set(kind, entityId, score)
        ratingsVersion.value++
    }

    // ---------- Каталог: поиск и карточки ----------

    private fun catalog() = graph.malCatalog() ?: error("Нужен Client ID MyAnimeList — подключите MAL в настройках")

    /** Поиск тайтлов: по-русски — через Shikimori (те же id, что на MAL), иначе — MAL. */
    suspend fun malSearch(kind: MediaKind, query: String): List<app.yearbook.collector.mal.MalSearchHit> =
        withContext(Dispatchers.Default) {
            if (app.yearbook.collector.mal.Shikimori.hasCyrillic(query)) {
                graph.shikimori.search(kind, query).map {
                    app.yearbook.collector.mal.MalSearchHit(kind, it.malId, it.russian ?: it.name, it.name, it.imageUrl, null, it.year, null, null)
                }
            } else catalog().search(kind, query)
        }

    suspend fun malDetails(kind: MediaKind, malId: Long): app.yearbook.collector.mal.MalDetails =
        withContext(Dispatchers.Default) { catalog().details(kind, malId) }

    /** Статус тайтла в моём списке (если он там есть). */
    fun myListItem(kind: MediaKind, malId: Long): MalListItem? =
        (if (kind == MediaKind.ANIME) malAnime else malManga).value.firstOrNull { it.malId == malId }

    suspend fun malAddToList(d: app.yearbook.collector.mal.MalDetails, status: MalListStatus): String = withContext(Dispatchers.Default) {
        val service = graph.malList()
        service.addToList(d, status)
        (if (d.kind == MediaKind.ANIME) malAnime else malManga).value = loadMal(d.kind)
        "«${d.title}» добавлено в список"
    }

    suspend fun gameInfo(gameId: String): app.yearbook.collector.metadata.GameInfo? =
        withContext(Dispatchers.Default) { graph.gameCatalog.details(gameId) }

    fun yearMode() { period.value = PeriodChoice.Year(period.value.period.startDate.year, todayOffset) }
    fun monthMode() {
        val d = period.value.period.startDate
        var m: PeriodChoice = PeriodChoice.Month(d.year, if (period.value is PeriodChoice.Year && d.year == today.year) today.month else d.month, todayOffset)
        // Январь года, в котором данные начались позже, пуст — сдвигаемся к первому месяцу с данными.
        repeat(12) { if (!isAvailable(m) && m.period.end <= graph.clock.nowMs()) m = m.next() }
        period.value = m
    }

    fun gameDetail(id: String): GameDetail? {
        val d = dashboard.value ?: return null
        val sessions = d.data.games.filter { it.gameId == id }
        if (sessions.isEmpty()) return null
        val union = Intervals.union(sessions.map { it.interval })
        val byMonth = Intervals.byDay(union).entries
            .groupBy { Calendar.fromEpochDay(it.key).let { c -> c.year * 100 + c.month } }
            .mapValues { e -> e.value.sumOf { it.value } }.toList().sortedBy { it.first }
        val sources = sessions.groupBy { it.source.name }.mapValues { (_, s) -> Intervals.total(s.map { it.interval }) }
        val first = sessions.first()
        return GameDetail(id, first.title, first.coverUrl, union.sumOf { it.length }, sessions.size, byMonth, sources)
    }

    // ---------- Привычки ----------

    private fun loadHabits(): List<HabitItem> {
        val weekStart = graph.clock.nowMs() - 7 * Calendar.DAY_MS
        return graph.sql.query(
            """
            SELECT h.id, h.name, h.category, h.unit, h.color_argb, h.icon, h.weekly_target,
                   COALESCE(SUM(COALESCE(s.ended_at, ?) - MAX(s.started_at, ?)), 0)
            FROM habit h
            LEFT JOIN activity_session s ON s.habit_id = h.id AND s.is_deleted = 0 AND COALESCE(s.ended_at, ?) > ?
            WHERE h.is_deleted = 0 AND h.is_archived = 0
            GROUP BY h.id ORDER BY h.sort_order, h.name
            """.trimIndent(),
            listOf(graph.clock.nowMs(), weekStart, graph.clock.nowMs(), weekStart),
        ) {
            HabitItem(
                it.string(0)!!, it.string(1)!!, HabitCategory.valueOf(it.string(2)!!), HabitUnit.valueOf(it.string(3)!!),
                it.long(4)!!, it.string(5)!!, it.long(7) ?: 0, it.double(6),
            )
        }
    }

    fun habitDays(habitId: String): Map<Long, Long> {
        val d = dashboard.value ?: return emptyMap()
        return Intervals.byDay(d.data.habits.filter { it.habitId == habitId }.map { it.interval })
    }

    fun createHabit(name: String, category: HabitCategory, unit: HabitUnit, color: Long, weeklyTargetHours: Double?) = io {
        graph.habits.createHabit(name, category, unit, color, category.name.lowercase(), weeklyTargetHours)
    }

    fun startTimer(habitId: String) = io { graph.habits.start(habitId) }
    fun stopTimer(sessionId: String) = io { graph.habits.stop(sessionId) }
    fun archiveHabit(habitId: String) = io { graph.habits.archiveHabit(habitId, true) }

    fun addManual(habitId: String, startMs: Long, endMs: Long, quantity: Double?, note: String?, tags: List<String>) = io {
        graph.habits.addManual(habitId, startMs, endMs, quantity, note, tags)
    }

    // ---------- Настройки ----------

    // ---------- Оформление (локальная настройка устройства) ----------

    val themeMode = MutableStateFlow(
        runCatching { ThemeMode.valueOf(graph.settings[KEY_THEME] ?: "") }.getOrDefault(ThemeMode.SYSTEM),
    )
    val palette = MutableStateFlow(
        runCatching { Palette.valueOf(graph.settings[KEY_PALETTE] ?: "") }
            .getOrDefault(if (platform.supportsDynamicColors) Palette.DYNAMIC else Palette.OCEAN),
    )

    fun setThemeMode(m: ThemeMode) { themeMode.value = m; saveSetting(KEY_THEME, m.name) }
    fun setPalette(p: Palette) { palette.value = p; saveSetting(KEY_PALETTE, p.name) }

    /** Быстрый переключатель: светлая ↔ тёмная (от текущей видимой). */
    fun toggleDark(currentlyDark: Boolean) = setThemeMode(if (currentlyDark) ThemeMode.LIGHT else ThemeMode.DARK)

    // ---------- Сводка подключений ----------

    val connections = MutableStateFlow<List<ConnectionInfo>>(emptyList())

    fun refreshConnections() = io {
        nick.value = graph.account.nick.takeIf { graph.account.loggedIn }
        connections.value = loadConnections()
    }

    /** Сервисы, которым нужен повторный вход. Отметку ставит фоновый сбор, поэтому перечитываем по таймеру. */
    val authProblems = MutableStateFlow<List<AuthProblem>>(emptyList())

    private fun refreshAuthProblems() {
        val now = graph.authAlerts.current()
        if (now == authProblems.value) return
        authProblems.value = now
        refreshConnections()
    }

    /** Войти в сервис заново прямо из плашки; null — вход через браузер для него не предусмотрен. */
    fun loginProvider(service: String): String? = when (service) {
        ConnectionSync.SPOTIFY -> "spotify"
        ConnectionSync.MAL -> "mal"
        else -> null
    }

    suspend fun relogin(service: String): Result<Unit> = withContext(Dispatchers.Default) {
        platform.login(loginProvider(service) ?: error("нет входа через браузер")).onSuccess {
            graph.authAlerts.clear(service) // если вход не помог, сбор поставит отметку снова
            platform.reloadCollectors()
            refreshAuthProblems()
        }
    }

    private fun ago(ms: Long?): String {
        if (ms == null || ms <= 0) return "данных пока нет"
        return "данные " + since(ms)
    }

    /** «5 мин назад» — когда последний раз удалось связаться с сервером; null — ещё ни разу. */
    fun lastSyncAgo(): String? = graph.settings[Settings.LAST_SYNC_AT]?.toLongOrNull()?.let(::since)

    private fun since(ms: Long): String {
        val d = graph.clock.nowMs() - ms
        return when {
            d < 2 * 60_000 -> "только что"
            d < 3_600_000 -> "${d / 60_000} мин назад"
            d < 86_400_000 -> "${d / 3_600_000} ч назад"
            else -> "${d / 86_400_000} дн. назад"
        }
    }

    private fun account(provider: String): String? =
        graph.sql.queryOne("SELECT display_name FROM integration_account WHERE provider = ? AND is_deleted = 0 ORDER BY updated_at DESC LIMIT 1", listOf(provider)) { it.string(0) }

    private fun maxOf(sqlText: String): Long? = graph.sql.queryOne(sqlText, emptyList()) { it.long(0) }

    private fun loadConnections(): List<ConnectionInfo> {
        val problems = graph.authAlerts.current().associateBy { it.service }
        return readConnections().map { c -> problems[c.name]?.takeIf { c.ok }?.let { c.copy(ok = false, text = "нужно внимание: ${it.reason}") } ?: c }
    }

    private fun readConnections(): List<ConnectionInfo> = buildList {
        val steamId = graph.settings[Settings.STEAM_ID]
        val steamKey = graph.vault.load(Settings.SECRET_STEAM_KEY) != null
        add(
            when {
                steamId != null && steamKey -> ConnectionInfo("Steam", true, "подключён · " + ago(maxOf("SELECT MAX(updated_at) FROM steam_playtime_snapshot")))
                steamId != null -> ConnectionInfo("Steam", false, "профиль есть, нужен ключ Web API")
                else -> ConnectionInfo("Steam", false, "не подключён")
            },
        )
        fun oauth(name: String, provider: String, has: Boolean, last: String) = add(
            if (has) ConnectionInfo(name, true, "подключён" + (account(provider)?.let { " как $it" } ?: "") + " · " + ago(maxOf(last)))
            else ConnectionInfo(name, false, "не подключён"),
        )
        oauth("Spotify", "SPOTIFY", graph.spotifyProvider()?.let { graph.tokens(it).hasTokens() } == true, "SELECT MAX(started_at) FROM spotify_play")
        oauth("MyAnimeList", "MAL", graph.malProvider()?.let { graph.tokens(it).hasTokens() } == true, "SELECT MAX(e.updated_at) FROM mal_list_entry e JOIN integration_account a ON a.id = e.account_id")
        val peers = graph.sql.query("SELECT display_name, last_sync_at FROM sync_peer") { it.string(0)!! to it.long(1) }
        add(
            if (peers.isEmpty() && graph.settings[Settings.RELAY_URI] == null) ConnectionInfo("Синхронизация", false, "войдите в аккаунт")
            else ConnectionInfo(
                "Синхронизация", true,
                peers.joinToString(", ") { (n, at) -> n + " (" + (at?.let { ago(it).removePrefix("данные ") } ?: "ещё не было") + ")" }
                    .ifEmpty { "через сервер" },
            ),
        )
        if (!platform.isDesktop) {
            add(ConnectionInfo("Статистика приложений", platform.hasUsageAccess, if (platform.hasUsageAccess) "доступ выдан" else "нужен доступ к статистике использования"))
        }
    }

    fun setting(key: String): String? = graph.settings[key]
    fun saveSetting(key: String, value: String?) = io {
        graph.settings[key] = value?.trim()?.ifEmpty { null }
        if (graph.connections.shares(key)) {
            if (value.isNullOrBlank()) graph.connections.forgotten(key)
            shareConnections()
        }
    }

    /** Отправить изменённые ключи на другие устройства. Без связи уйдут при следующей синхронизации. */
    private suspend fun shareConnections() { runCatching { graph.connections.sync() } }

    /** Отключить сервис: здесь и, если подключения общие, на остальных устройствах. */
    suspend fun disconnect(service: String): String = withContext(Dispatchers.Default) {
        val shared = graph.connections.active
        val sent = runCatching { graph.connections.disconnect(service) }.isSuccess
        platform.reloadCollectors()
        refreshConnections()
        when {
            !shared -> "$service отключён"
            sent -> "$service отключён на всех ваших устройствах"
            else -> "$service отключён здесь. На остальных отключится, когда появится связь с сервером"
        }
    }

    suspend fun setShareConnections(enabled: Boolean): String = withContext(Dispatchers.Default) {
        graph.connections.enabled = enabled
        if (!enabled) return@withContext "Это устройство больше не делится подключениями. Текущие на нём остались."
        val r = graph.connections.sync()
        refreshConnections()
        if (r.received.isEmpty()) "Подключения общие на всех ваших устройствах" else "Подключено: " + r.received.joinToString(", ")
    }
    // ---------- Раскладка: разделы меню, нижняя панель телефона, плитки обзора ----------

    /** Разделы меню: порядок и скрытые. «Крутки» до появления этой настройки включались отдельно — учитываем. */
    val sections = MutableStateFlow(Layout.decode(graph.settings[KEY_SECTIONS], Sections.menuDefaults(graph.settings[Settings.GACHA_ENABLED] == "true")))
    val phoneBar = MutableStateFlow(Layout.decode(graph.settings[KEY_PHONE_BAR], Sections.phoneDefaults))
    private val tilesWide = MutableStateFlow(Layout.decode(graph.settings[KEY_TILES], OverviewTile.defaults))
    private val tilesPhone = MutableStateFlow(Layout.decode(graph.settings[KEY_TILES_PHONE], OverviewTile.defaults))

    /** Плитки обзора: у узкого экрана и у широкого раскладка своя. */
    fun tiles(compact: Boolean): StateFlow<List<LayoutItem<OverviewTile>>> = if (compact) tilesPhone else tilesWide

    fun setSections(items: List<LayoutItem<Destination>>) {
        sections.value = items
        io { graph.settings[KEY_SECTIONS] = Layout.encode(sections.value) }
    }

    fun setPhoneBar(items: List<LayoutItem<Destination>>) {
        phoneBar.value = items
        io { graph.settings[KEY_PHONE_BAR] = Layout.encode(phoneBar.value) }
    }

    fun setTiles(compact: Boolean, items: List<LayoutItem<OverviewTile>>) {
        val state = if (compact) tilesPhone else tilesWide
        state.value = items
        // Пишем текущее значение, а не items: записи идут параллельно, и последней могла бы лечь устаревшая.
        io { graph.settings[if (compact) KEY_TILES_PHONE else KEY_TILES] = Layout.encode(state.value) }
    }

    /** Ник вошедшего пользователя; null — входа нет. */
    val nick = MutableStateFlow(graph.account.nick.takeIf { graph.account.loggedIn })
    fun setAutostart(enabled: Boolean) = io {
        Log.i("ui", "автозапуск: $enabled"); graph.settings[Settings.AUTOSTART] = enabled.toString(); platform.applyAutostart() }
    fun saveSecret(key: String, value: String?) = io {
        if (value.isNullOrBlank()) { graph.vault.delete(key); graph.connections.forgotten(key) }
        else graph.vault.save(key, value.trim().encodeToByteArray())
        platform.reloadCollectors()
        shareConnections()
    }
    fun hasSecret(key: String): Boolean = graph.vault.load(key) != null

    /**
     * SteamID64 из того, что вставил пользователь: число, ссылка /profiles/… или /id/<имя>
     * (последнее — через Web API, нужен сохранённый ключ). Сохраняет и перезапускает коллекторы.
     */
    suspend fun applySteamProfile(input: String): String = withContext(Dispatchers.Default) {
        val id = SteamIdParser.fromText(input)
            ?: SteamIdParser.vanityName(input)?.let { name ->
                val key = graph.vault.load(Settings.SECRET_STEAM_KEY)?.decodeToString()
                    ?: error("Для ссылки вида /id/$name сначала сохраните ключ Web API — или вставьте ссылку /profiles/7656…")
                SteamWebApi(graph.http) { key }.resolveVanity(name) ?: error("Steam не нашёл профиль «$name»")
            }
            ?: error("Не похоже на SteamID64 или ссылку на профиль Steam")
        graph.settings[Settings.STEAM_ID] = id
        platform.reloadCollectors()
        shareConnections()
        id
    }

    suspend fun detectSteamProfile(): String {
        val id = platform.detectSteamId() ?: error("Локальный Steam не найден или в нём ещё не входили")
        graph.settings[Settings.STEAM_ID] = id
        platform.reloadCollectors()
        shareConnections()
        return id
    }

    // ---------- Отслеживаемые приложения (Android: UsageStats, ПК: процессы) ----------

    val appAssignments = MutableStateFlow<Map<String, AppAssignment>>(emptyMap())

    /** Названия отслеживаемых приложений: программу могли удалить или не найти, а отвязать её нужно уметь. */
    val trackedLabels = MutableStateFlow<Map<String, String>>(emptyMap())

    fun refreshTrackedApps() = io {
        trackedLabels.value = graph.sql.query("SELECT package_name, label FROM tracked_app WHERE is_enabled = 1 AND is_deleted = 0") {
            it.string(0)!! to it.string(1)!!
        }.toMap()
        appAssignments.value = graph.sql.query(
            "SELECT package_name, category, game_id, habit_id FROM tracked_app WHERE is_enabled = 1 AND is_deleted = 0",
        ) {
            it.string(0)!! to when {
                it.string(2) != null -> AppAssignment.Game
                it.string(3) != null -> AppAssignment.Habit(it.string(3)!!)
                else -> AppAssignment.Category(AppCategory.valueOf(it.string(1)!!))
            }
        }.toMap()
    }


    /** Общий поиск по всем своим данным: игры, тайтлы, исполнители, треки, альбомы, фильмы. Музыка — только прослушанная. */
    suspend fun searchLocal(query: String): List<SearchHit> = withContext(Dispatchers.Default) {
        if (query.isBlank()) return@withContext emptyList()
        val q = query.trim()
        // Сравнение — в Kotlin, а не LIKE: SQLite не приводит регистр русских букв.
        fun <T> List<T>.found(text: (T) -> String, title: (T) -> String, hit: (T) -> SearchHit): List<SearchHit> =
            filter { app.yearbook.analytics.textMatches(text(it), q) }
                .sortedByDescending { title(it).startsWith(q, ignoreCase = true) }.take(SEARCH_LIMIT).map(hit)
        fun rows(sql: String) = graph.sql.query(sql) { r -> List(5) { r.string(it) } }
        fun List<List<String?>>.hits(hit: (List<String?>) -> SearchHit) = found({ "${it[1]} ${it[4].orEmpty()}" }, { it[1]!! }, hit)
        val music = app.yearbook.analytics.MusicLibrary.load(graph.sql)
        fun List<app.yearbook.analytics.MusicLibrary.Entry>.music(kind: String, open: (String) -> Entity) =
            found({ it.title }, { it.item.name }) { SearchHit(open(it.item.id), it.item.name, kind, it.item.imageUrl, it.by.ifEmpty { null }) }

        rows("SELECT id, title, cover_url, NULL, NULL FROM game WHERE is_deleted = 0 AND merged_into_id IS NULL")
            .hits { SearchHit(Entity.Game(it[0]!!), it[1]!!, "Игра", it[2]) } +
            rows("SELECT id, title, image_url, kind, title_en FROM mal_media WHERE is_deleted = 0")
                .hits { SearchHit(Entity.MalMedia(it[0]!!), it[1]!!, if (it[3] == "ANIME") "Аниме" else "Манга", it[2]) } +
            music.artists.music("Исполнитель") { Entity.Artist(it) } +
            music.tracks.music("Трек") { Entity.Track(it) } +
            music.albums.music("Альбом") { Entity.Album(it) } +
            rows("SELECT CAST(tmdb_id AS TEXT), title, poster_url, kind, original_title FROM watch_item WHERE is_deleted = 0")
                .hits { SearchHit(Entity.Movie(it[0]!!.toLong(), it[3] == "TV"), it[1]!!, if (it[3] == "TV") "Сериал" else "Фильм", it[2]) }
    }

    /** Стек открытых страниц (игра, тайтл, трек, артист…) поверх текущего раздела. */
    val nav = EntityNav()

    /** id строки mal_media → номер на MAL (для перехода из топов, где есть только локальный id). */
    fun malRefOf(mediaId: String): Entity.Mal? = graph.sql.queryOne(
        "SELECT kind, mal_id FROM mal_media WHERE id = ?", listOf(mediaId),
    ) { Entity.Mal(MediaKind.valueOf(it.string(0)!!), it.long(1)!!) }

    /** Android: приложение свёрнуто/развёрнуто. При возврате заново проверяет новые программы. */
    fun setVisible(shown: Boolean) {
        if (shown && !visible.value) checkNewApps()
        visible.value = shown
    }

    /** Программы, появившиеся после прошлого открытия, — для плашки «Новая программа». */
    val newApps = MutableStateFlow<List<InstalledApp>>(emptyList())

    fun checkNewApps() = io {
        val apps = platform.installedApps().filter { !it.running }.takeIf { it.isNotEmpty() } ?: return@io
        val known = graph.settings[Settings.KNOWN_APPS]
        if (known == null) {
            // Первый запуск: всё, что уже стоит, считаем знакомым — спрашиваем только о новом.
            graph.settings[Settings.KNOWN_APPS] = apps.joinToString("\n") { app.yearbook.apps.AppNames.key(it.label) }
            return@io
        }
        val seen = known.lines().toSet()
        val tracked = graph.sql.query("SELECT package_name FROM tracked_app WHERE is_deleted = 0") { it.string(0)!! }.toSet()
        newApps.value = apps.filter { app.yearbook.apps.AppNames.key(it.label) !in seen && it.packageName !in tracked }
    }

    /** Пользователь увидел программы (отметил или отказался) — больше о них не спрашивать. */
    fun markAppsSeen(apps: List<InstalledApp>) = io {
        val known = graph.settings[Settings.KNOWN_APPS].orEmpty().lines().filter { it.isNotBlank() }
        graph.settings[Settings.KNOWN_APPS] = (known + apps.map { app.yearbook.apps.AppNames.key(it.label) }).distinct().joinToString("\n")
        val gone = apps.map { it.packageName }.toSet()
        newApps.value = newApps.value.filter { it.packageName !in gone }
    }

    fun assignApp(app: InstalledApp, assignment: AppAssignment) = io {
        if (newApps.value.any { it.packageName == app.packageName }) markAppsSeen(listOf(app))
        val desktop = app.packageName.startsWith("exe:")
        val id = if (desktop) Ids.v5("desktop-app:${app.packageName.lowercase()}") else Ids.androidApp(app.packageName)
        val gameId = if (assignment == AppAssignment.Game) {
            // Игра сливается с той же игрой с других устройств и из Steam по названию.
            graph.ingest.ensureGame(GameKey(app.label, if (desktop) GamePlatform.PC else GamePlatform.ANDROID))
        } else null
        graph.writer.write {
            upsert(
                "tracked_app",
                mapOf(
                    "id" to id, "package_name" to app.packageName, "label" to app.label,
                    "category" to when (assignment) {
                        AppAssignment.Game -> AppCategory.GAME
                        is AppAssignment.Category -> assignment.category
                        else -> AppCategory.OTHER
                    }.name,
                    "game_id" to gameId,
                    "habit_id" to (assignment as? AppAssignment.Habit)?.habitId,
                    "is_enabled" to (assignment != AppAssignment.None),
                ),
            )
        }
        appAssignments.value = if (assignment == AppAssignment.None) appAssignments.value - app.packageName
        else appAssignments.value + (app.packageName to assignment)
        platform.reloadCollectors()
    }

    // ---------- Правила распознавания игр (десктоп) ----------

    val rules = MutableStateFlow<List<RuleItem>>(emptyList())

    fun refreshRules() = io {
        rules.value = graph.sql.query(
            "SELECT r.id, r.match_kind, r.pattern, g.title, r.title_regex, r.is_ignore FROM game_rule r " +
                "LEFT JOIN game g ON g.id = r.game_id WHERE r.is_deleted = 0 ORDER BY r.priority DESC, r.created_at",
        ) { RuleItem(it.string(0)!!, GameMatchKind.valueOf(it.string(1)!!), it.string(2)!!, it.string(3), it.string(4), it.long(5) == 1L) }
    }

    /** Правило: процесс/путь/заголовок → игра с названием [title] (или название из группы [titleRegex]); [ignore] — исключение. */
    fun addRule(kind: GameMatchKind, pattern: String, title: String?, titleRegex: String?, ignore: Boolean) = io {
        val gameId = title?.takeIf { it.isNotBlank() && !ignore }?.let { graph.ingest.ensureGame(GameKey(it.trim())) }
        graph.writer.write {
            upsert(
                "game_rule",
                mapOf(
                    "id" to Ids.v7(graph.clock.nowMs()), "priority" to 10L, "match_kind" to kind.name, "pattern" to pattern.trim(),
                    "title_regex" to titleRegex?.takeIf { it.isNotBlank() }, "game_id" to gameId, "is_ignore" to ignore,
                ),
            )
        }
        refreshRules()
    }

    fun deleteRule(id: String) = io { graph.writer.write { softDelete("game_rule", id) }; refreshRules() }

    // Блоки init — в конце класса: корутины на Main.immediate стартуют сразу и должны видеть все поля уже созданными.
    init {
        // Автокопия базы раз в неделю — через минуту после запуска, чтобы не тормозить старт.
        io {
            kotlinx.coroutines.delay(60_000)
            platform.backupDir?.let { dir -> runCatching { backups.autoBackupIfDue(dir) } }
        }
    }

    init {
        viewModelScope.launch(Dispatchers.Default) {
            while (true) { runCatching { refreshAuthProblems() }; delay(10_000) }
        }
        viewModelScope.launch {
            combine(period, visibleChanges.debounce(800).onEach { dataVersion.value++ }) { p, _ -> p }.collect { p ->
                guarded("посчитать статистику") { dashboard.value = compute(p) }
            }
        }
        viewModelScope.launch {
            // conflate: во время синхронизации изменения идут пачками, перечитываем только последнее состояние.
            dbChanges.conflate().collect {
                guarded("прочитать данные") {
                    val t = withContext(Dispatchers.Default) { graph.habits.runningTimers() }
                    if (t != timers.value || !timersShown) { timersShown = true; timers.value = t; platform.onTimersChanged(t) }
                }
                delay(300)
            }
        }
        viewModelScope.launch {
            visibleChanges.conflate().collect {
                guarded("прочитать данные") {
                    habits.value = withContext(Dispatchers.Default) { loadHabits() }
                    withContext(Dispatchers.Default) {
                        refreshMal()
                        dataStart.value = loadDataStart()
                        allTimeGames.value = loadAllTimeGames()
                    }
                }
                delay(300)
            }
        }
        viewModelScope.launch {
            // Часы для идущих таймеров — только пока окно видно.
            visible.collectLatest { shown -> while (shown && isActive) { now.value = graph.clock.nowMs(); delay(1_000) } }
        }
        checkNewApps()
    }

    // ---------- Друзья ----------

    /** Делиться ли статистикой с друзьями (по умолчанию нет). */
    var shareWithFriends: Boolean
        get() = graph.settings[app.yearbook.social.SocialService.SHARE] == "1"
        set(v) { graph.settings[app.yearbook.social.SocialService.SHARE] = if (v) "1" else null }

    val profilePublishedAt: Long? get() = graph.settings[app.yearbook.social.SocialService.PUBLISHED_AT]?.toLongOrNull()

    /** Свой профиль в том виде, в каком его видят друзья: итоги текущего года и месяца плюс игры за всё время. */
    suspend fun myProfile(): app.yearbook.social.SharedProfile = withContext(Dispatchers.Default) {
        val now = graph.clock.nowMs()
        val off = graph.clock.utcOffsetMinutes(now)
        val d = Calendar.localDate(now, off)
        val year = PeriodChoice.Year(d.year, off)
        val month = PeriodChoice.Month(d.year, d.month, off)
        val refs = app.yearbook.social.ProfileRefs(graph.sql)
        app.yearbook.social.SharedProfile(
            nick = graph.account.nick.orEmpty(), updatedAt = now,
            periods = mapOf(
                app.yearbook.social.SharedProfile.YEAR to app.yearbook.social.ProfilePeriod.from(year.label(), compute(year).stats, refs),
                app.yearbook.social.SharedProfile.MONTH to app.yearbook.social.ProfilePeriod.from(month.label(), compute(month).stats, refs),
            ),
            allTimeGames = loadAllTimeGames().take(30).map {
                app.yearbook.social.ProfileItem(it.name, it.valueMs, it.count, it.imageUrl, refs.ref(app.yearbook.social.RefKind.GAME, it.id))
            },
        )
    }

    /** Профили всех друзей, которые делятся статистикой (для сравнения нескольких и для Итогов). */
    suspend fun friendProfiles(): Map<String, app.yearbook.social.SharedProfile> = withContext(Dispatchers.Default) {
        if (!graph.social.available) return@withContext emptyMap()
        val friends = runCatching { graph.social.friends() }.getOrDefault(emptyList())
            .filter { it.status == app.yearbook.social.FriendStatus.FRIEND && it.profileUpdatedAt != null }
        friends.mapNotNull { f -> runCatching { graph.social.profile(f.nick) }.getOrNull()?.let { f.nick to it } }.toMap()
    }

    /**
     * Истории про друзей для Итогов. Друзья публикуют только текущие год и месяц, поэтому для прошлых периодов — пусто.
     */
    suspend fun friendStoryCards(choice: PeriodChoice): List<app.yearbook.analytics.StoryCard> = withContext(Dispatchers.Default) {
        val now = graph.clock.nowMs()
        val d = Calendar.localDate(now, graph.clock.utcOffsetMinutes(now))
        val key = when (choice) {
            is PeriodChoice.Year -> if (choice.year == d.year) app.yearbook.social.SharedProfile.YEAR else null
            is PeriodChoice.Month -> if (choice.year == d.year && choice.month == d.month) app.yearbook.social.SharedProfile.MONTH else null
        } ?: return@withContext emptyList()
        val friends = friendProfiles().mapNotNull { (n, p) -> p.periods[key]?.let { n to it } }.toMap()
        if (friends.isEmpty()) return@withContext emptyList()
        val mine = myProfile().periods[key] ?: return@withContext emptyList()
        app.yearbook.analytics.friendStories("Вы", linkedMapOf("Вы" to mine) + friends)
    }

    /** Открыть позицию из чужого (или своего) профиля: по глобальной ссылке, а без неё — поиск по названию. */
    fun openShared(item: app.yearbook.social.ProfileItem) {
        viewModelScope.launch { nav.open(withContext(Dispatchers.Default) { resolveShared(item.name, item.ref) }) }
    }

    fun openShared(name: String, ref: String?) = openShared(app.yearbook.social.ProfileItem(name, 0, ref = ref))

    private fun resolveShared(name: String, ref: String?): Entity {
        val p = ref?.split(':').orEmpty()
        val sql = graph.sql
        fun one(q: String, a: Any) = runCatching { sql.queryOne(q, listOf(a)) { it.string(0) } }.getOrNull()
        return when (p.getOrNull(0)) {
            "steam" -> p.getOrNull(1)?.toLongOrNull()?.let { one("SELECT id FROM game WHERE steam_app_id = ? AND merged_into_id IS NULL AND is_hidden = 0", it) }?.let { Entity.Game(it) }
            "game" -> p.getOrNull(1)?.let { id -> one("SELECT id FROM game WHERE id = ?", id) }?.let { Entity.Game(it) }
            "spotify" -> p.getOrNull(1)?.let { one("SELECT id FROM artist WHERE spotify_id = ?", it) }?.let { Entity.Artist(it) }
            "mal" -> p.getOrNull(2)?.toLongOrNull()?.let { id ->
                MediaKind.entries.firstOrNull { it.name == p[1] }?.let { Entity.Mal(it, id) }
            }
            "tmdb" -> p.getOrNull(2)?.toLongOrNull()?.let { Entity.Movie(it, p[1].equals("TV", ignoreCase = true)) }
            else -> null
        } ?: Entity.Search(name)
    }

    suspend fun publishProfile(): String {
        graph.social.publish(myProfile())
        graph.settings[app.yearbook.social.SocialService.PUBLISHED_AT] = graph.clock.nowMs().toString()
        return "Профиль для друзей обновлён"
    }

    /** Включить или выключить «Делиться с друзьями»: выключение снимает профиль с сервера. */
    suspend fun setSharing(on: Boolean): String {
        if (on) { shareWithFriends = true; return publishProfile() }
        shareWithFriends = false
        graph.social.unpublish()
        graph.settings[app.yearbook.social.SocialService.PUBLISHED_AT] = null
        return "Друзья больше не видят вашу статистику"
    }

    init {
        // Профиль для друзей обновляется сам, не чаще раза в 30 минут, пока включено «Делиться».
        io {
            delay(90_000)
            while (true) { // отменяется вместе с viewModelScope на delay
                val last = profilePublishedAt ?: 0L
                if (shareWithFriends && graph.account.loggedIn && graph.clock.nowMs() - last > 30 * 60_000L) runCatching { publishProfile() }
                delay(10 * 60_000L)
            }
        }
    }

    /** Действие в фоне. Ошибка не роняет приложение: она уходит в журнал. */
    private fun io(block: suspend () -> Unit) {
        viewModelScope.launch(Dispatchers.Default) {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("ui", "действие не удалось", e)
            }
        }
    }

    /** Подробный журнал: каждый запрос и сбор. Демон на ПК подхватывает настройку сам. */
    fun setVerboseLog(on: Boolean) = io { graph.settings[Settings.LOG_VERBOSE] = on.toString(); Log.verbose(on) }
}
