package app.yearbook

import app.yearbook.account.ConnectionSync
import app.yearbook.core.Calendar

import app.cash.sqldelight.db.SqlDriver
import app.yearbook.analytics.AnalyticsRepository
import app.yearbook.auth.CredentialVault
import app.yearbook.auth.OAuthProvider
import app.yearbook.auth.TokenManager
import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.mal.MalCollector
import app.yearbook.collector.mal.MalListService
import app.yearbook.collector.mal.MalWebApi
import app.yearbook.collector.metadata.GameMetadataSource
import app.yearbook.collector.metadata.IgdbSource
import app.yearbook.collector.metadata.MetadataCollector
import app.yearbook.collector.metadata.RawgSource
import app.yearbook.collector.spotify.SpotifyCollector
import app.yearbook.collector.spotify.SpotifyWebApi
import app.yearbook.collector.steam.SteamCollector
import app.yearbook.collector.steam.SteamWebApi
import app.yearbook.core.WallClock
import app.yearbook.db.SqlDelightPort
import app.yearbook.db.YearbookDatabase
import app.yearbook.db.createDatabase
import app.yearbook.funfacts.FunFactsEngine
import app.yearbook.habits.HabitService
import app.yearbook.ingest.Ingest
import app.yearbook.net.Http
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.DeviceRegistry
import app.yearbook.sync.LeaseManager
import app.yearbook.sync.RelayConfig
import app.yearbook.sync.SyncEngine
import app.yearbook.sync.SyncSession
import app.yearbook.sync.SyncWriter
import kotlinx.datetime.TimeZone
import kotlinx.datetime.offsetAt
import kotlin.time.Clock
import kotlin.time.Instant

/** Системные часы: смещение берётся для конкретного момента (учёт перехода на летнее время). */
object SystemClock : WallClock {
    override fun nowMs(): Long = Clock.System.now().toEpochMilliseconds()
    override fun utcOffsetMinutes(atMs: Long): Int =
        TimeZone.currentSystemDefault().offsetAt(Instant.fromEpochMilliseconds(atMs)).totalSeconds / 60
}

/**
 * Настройки устройства (local_state, ключи `setting:*`). Секреты здесь не хранятся — они в [CredentialVault].
 * Настройки не синхронизируются: на каждом устройстве свой набор включённых коллекторов.
 */
class Settings(private val sql: SqlPort) {
    operator fun get(key: String): String? =
        sql.queryOne("SELECT value FROM local_state WHERE key = ?", listOf("setting:$key")) { it.string(0) }

    operator fun set(key: String, value: String?) {
        if (value == null) sql.execute("DELETE FROM local_state WHERE key = ?", listOf("setting:$key"))
        else sql.execute(
            "INSERT INTO local_state(key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            listOf("setting:$key", value),
        )
    }

    fun flag(key: String, default: Boolean = false): Boolean = this[key]?.toBooleanStrictOrNull() ?: default

    companion object {
        const val STEAM_ID = "steam.id"
        /** Номер аккаунта Steam (32-битный) для статистики Deadlock, если отличается от подключённого Steam. */
        const val DEADLOCK_ACCOUNT = "deadlock.account"
        const val SPOTIFY_CLIENT_ID = "spotify.clientId"
        const val MAL_CLIENT_ID = "mal.clientId"
        const val IGDB_CLIENT_ID = "igdb.clientId"
        const val RELAY_URI = "relay.uri"
        const val DEVICE_NAME = "device.name"
        /** Общие подключения к сервисам на всех устройствах аккаунта (по умолчанию включено). */
        const val SYNC_CONNECTIONS = "sync.connections"
        const val COLLECT_PROCESSES = "collect.processes"
        /** Подробный журнал: каждый запрос и сбор (см. [app.yearbook.log.Log]). Своя настройка у каждого устройства. */
        const val LOG_VERBOSE = "log.verbose"
        const val COLLECT_SPOTIFY_WINDOW = "collect.spotifyWindow"
        /** YouTube/YouTube Music по заголовкам вкладок браузера (ПК) и медиасессиям (Android). */
        const val COLLECT_YOUTUBE = "collect.youtube"
        const val AUTOSTART = "desktop.autostart"
        /** Закрытие окна: "tray" — демон остаётся в трее (по умолчанию), "exit" — выйти полностью. */
        const val CLOSE_ACTION = "desktop.close_action"
        const val NOTIFY_ON_TRAY = "desktop.notify_on_tray"
        /** Уведомлять о новых установленных программах. */
        const val NOTIFY_NEW_APPS = "apps.notify_new"
        /** Названия программ (нижний регистр, по строке), которые пользователь уже видел в Yearbook. */
        const val KNOWN_APPS = "apps.known"
        /** Программы, о которых уже сообщило уведомление. */
        const val NOTIFIED_APPS = "apps.notified"
        const val LANGUAGE = "ui.language"
        /** Когда последний раз удалось связаться с сервером синхронизации (UTC ms). */
        const val LAST_SYNC_AT = "sync.last_at"
        /** Проверять новые версии приложения самому (по умолчанию включено). */
        const val UPDATE_AUTO = "update.auto"
        const val UPDATE_LATEST = "update.latest"
        const val UPDATE_CHECKED_AT = "update.checked_at"
        const val UPDATE_NOTIFIED = "update.notified"
        /** Раздел «Крутки» HoYoverse (по умолчанию скрыт). */
        const val GACHA_ENABLED = "hoyo.gacha"

        // Ключи CredentialVault.
        const val SECRET_STEAM_KEY = "steam.apiKey"
        const val SECRET_IGDB = "igdb.clientSecret"
        const val SECRET_RAWG = "rawg.apiKey"
    }
}

/** Описание устройства для реестра и аренды. */
data class DeviceProfile(val name: String, val platform: String, val formFactor: String, val leasePriority: Long)

/**
 * Корень композиции: ручное DI без рефлексии — одинаково для Android, JVM и Kotlin/Native.
 * Один экземпляр на процесс (UI-процесс десктопа, демон, Android-приложение).
 */
class AppGraph(
    val driver: SqlDriver,
    val clock: WallClock,
    val vault: CredentialVault,
    profile: DeviceProfile,
    /** Redirect для OAuth: loopback демона на десктопе, deep link на Android. */
    private val oauthRedirect: (provider: String) -> String,
) {
    val database: YearbookDatabase = createDatabase(driver)
    val sql: SqlPort = SqlDelightPort(driver, database)
    val identity: DeviceIdentity = DeviceIdentity.load(sql, clock::nowMs)
    val writer = SyncWriter(sql, identity, clock::nowMs)
    val engine = SyncEngine(sql, identity.hlc, clock::nowMs)
    val ingest = Ingest(sql, writer, clock)
    val habits = HabitService(sql, ingest, clock::nowMs)
    val analytics = AnalyticsRepository(sql, clock::nowMs)
    val leases = LeaseManager(sql, writer, clock::nowMs)
    val settings = Settings(sql)
    val authAlerts = app.yearbook.collector.AuthAlerts(sql, clock::nowMs)
    val http by lazy { Http.client() }
    val updates by lazy { app.yearbook.update.AppUpdates(settings, { http }, clock::nowMs) }
    val deviceName: String = settings[Settings.DEVICE_NAME] ?: profile.name
    val devicePlatform: String = profile.platform

    init {
        DeviceRegistry.register(writer, deviceName, profile.platform, profile.formFactor, profile.leasePriority, clock.nowMs())
    }

    fun syncSession() = SyncSession(engine, identity.deviceId, deviceName)

    fun relayConfig(): RelayConfig? = settings[Settings.RELAY_URI]?.let(RelayConfig::parse)

    fun funFacts(userJson: String?) = FunFactsEngine.load(userJson)

    fun spotifyProvider(): OAuthProvider? =
        (settings[Settings.SPOTIFY_CLIENT_ID]?.ifBlank { null } ?: BuiltInKeys.spotifyClientId ?: account.serverKey("spotify"))?.let { OAuthProvider.spotify(it, oauthRedirect("spotify")) }

    fun malProvider(): OAuthProvider? =
        (settings[Settings.MAL_CLIENT_ID]?.ifBlank { null } ?: BuiltInKeys.malClientId ?: account.serverKey("mal"))?.let { OAuthProvider.mal(it, oauthRedirect("mal")) }

    fun tokens(provider: OAuthProvider) = TokenManager(http, vault, provider, clock::nowMs) { connections.sync() }

    /** Общие для устройств аккаунта ключи и входы. */
    val connections by lazy {
        ConnectionSync(account, ::relayConfig, vault, settings, sql, clock::nowMs) { service ->
            when (service) {
                ConnectionSync.SPOTIFY -> spotifyProvider()?.clientId
                ConnectionSync.MAL -> malProvider()?.clientId
                else -> null
            }
        }
    }

    /** Ключи внешних API: свой → встроенный → сервер. */
    val account by lazy { app.yearbook.account.AccountService(http, settings, vault) { identity.deviceId } }
    val social by lazy { app.yearbook.social.SocialService(account) }
    val nowPublisher by lazy { app.yearbook.social.NowPublisher(sql, settings, identity.deviceId, clock::nowMs, { social.available }, social::putNow) }
    val keys by lazy {
        app.yearbook.keys.KeyProvider(vault) { k ->
            when (k) {
                app.yearbook.keys.ApiKey.TMDB -> account.serverKey("tmdb")
                app.yearbook.keys.ApiKey.RAWG -> account.serverKey("rawg")
                else -> null
            }
        }
    }
    val tmdb by lazy { app.yearbook.collector.movies.TmdbCatalog(http, metaCache) { keys[app.yearbook.keys.ApiKey.TMDB] } }
    val watchlist by lazy { app.yearbook.collector.movies.WatchList(sql, writer, clock) }
    val ratings by lazy { app.yearbook.collector.Ratings(sql, writer) }

    val youtube by lazy { app.yearbook.collector.youtube.YouTubeStore(sql, writer, clock) }
    /** Распознавание треков YouTube Music. */
    private val musicGenres by lazy { app.yearbook.collector.music.MusicGenreCollector(sql, writer, ingest, { music.genres(it.name, it.spotifyId, it.isrcs) }) }
    val ytMusic by lazy { app.yearbook.collector.youtube.YtMusicMatcher(sql, writer, { music.searchTracks(it) }, { music.trackDetails(it) }, clock::nowMs, { engine.replayMissing("yt_match") }) }
    val gacha by lazy { app.yearbook.collector.hoyo.GachaService(http, sql, writer) }
    val hoyolab by lazy { app.yearbook.collector.hoyo.HoyoLab(http, vault) }

    /** Кэш ответов внешних каталогов (общий для всех страниц). */
    val metaCache by lazy { app.yearbook.collector.metadata.MetaCache(sql, clock::nowMs) }
    val deadlock by lazy { app.yearbook.collector.deadlock.Deadlock(http, metaCache) }
    val deadlockLive by lazy { app.yearbook.collector.deadlock.DeadlockLive(http, clock::nowMs) }
    val shikimori by lazy { app.yearbook.collector.mal.Shikimori(http, metaCache) }
    val music by lazy { app.yearbook.collector.music.MusicCatalog(http, metaCache) }

    val gameCatalog: app.yearbook.collector.metadata.GameCatalog by lazy {
        app.yearbook.collector.metadata.GameCatalog(http, sql, { keys[app.yearbook.keys.ApiKey.RAWG] }, clock::nowMs)
    }

    /** Каталог MAL: работает с одним Client ID, вход не обязателен. */
    fun malCatalog(): app.yearbook.collector.mal.MalCatalog? = malProvider()?.let { p ->
        app.yearbook.collector.mal.MalCatalog(http, p.clientId, tokens(p), sql, clock::nowMs)
    }

    /** Клиент MAL от имени пользователя; null — вход не выполнен. */
    private fun malApi(): MalWebApi? = malProvider()?.let(::tokens)?.takeIf { it.hasTokens() }?.let { MalWebApi(http, it) }

    val malConnected: Boolean get() = malApi() != null

    /** Свой список аниме и манги: со входом отметки уходят в MAL, без него ведутся локально. */
    fun malList(): MalListService = malListService(malApi())

    /** Только чтение списка: без обращения к хранилищу секретов. */
    fun malListOffline(): MalListService = malListService(null)

    private fun malListService(api: MalWebApi?) = MalListService(api, ingest, sql, clock::nowMs) {
        val now = clock.nowMs()
        Calendar.localDate(now, clock.utcOffsetMinutes(now)).toString()
    }

    /** Импорт выгрузки данных Spotify. */
    val spotifyHistory by lazy { app.yearbook.collector.spotify.SpotifyHistory(sql, writer, { clock.utcOffsetMinutes(it).toLong() }, clock::nowMs) }

    /** Сведение локального списка с MAL. */
    fun malMerge() = app.yearbook.collector.mal.MalMerge(malApi(), ingest, sql)

    /** Облачные коллекторы, для которых есть настройки и вход. Процессные — платформенные, их добавляет хост. */
    fun cloudCollectors(): List<ActivityCollector> = buildList {
        val steamKey = vault.load(Settings.SECRET_STEAM_KEY)?.decodeToString()
        val steamId = settings[Settings.STEAM_ID]
        if (steamKey != null && steamId != null) {
            add(SteamCollector(SteamWebApi(http) { steamKey }, steamId, ingest, sql, clock::nowMs))
        }
        spotifyProvider()?.let(::tokens)?.takeIf { it.hasTokens() }?.let { t ->
            add(SpotifyCollector(SpotifyWebApi(http, t), ingest, sql, clock::nowMs))
        }
        malApi()?.let { add(MalCollector(it, ingest, sql)) }
        if (settings.flag(Settings.COLLECT_YOUTUBE, default = true)) add(ytMusic)
        add(musicGenres)
        val sources = buildList<GameMetadataSource> {
            val igdbId = settings[Settings.IGDB_CLIENT_ID]?.ifBlank { null } ?: BuiltInKeys.igdbClientId
            val igdbSecret = vault.load(Settings.SECRET_IGDB)?.decodeToString()
            if (igdbId != null && igdbSecret != null) add(IgdbSource(http, igdbId, igdbSecret, clock::nowMs))
            keys[app.yearbook.keys.ApiKey.RAWG]?.let { add(RawgSource(http, it)) }
        }
        if (sources.isNotEmpty()) add(MetadataCollector(sources, ingest))
    }
}
