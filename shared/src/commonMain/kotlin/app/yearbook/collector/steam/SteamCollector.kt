package app.yearbook.collector.steam

import app.yearbook.collector.ActivityCollector
import app.yearbook.collector.CollectorKind
import app.yearbook.collector.HostState
import app.yearbook.core.Calendar
import app.yearbook.core.Ids
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.ingest.GameKey
import app.yearbook.ingest.Ingest
import app.yearbook.sql.SqlPort
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

data class SteamOwnedGame(val appId: Long, val name: String, val playtimeForeverMin: Long, val playtime2WeeksMin: Long?)

data class SteamPresence(val personaName: String, val avatarUrl: String?, val gameAppId: Long?, val gameName: String?)

interface SteamApi {
    suspend fun ownedGames(steamId: String): List<SteamOwnedGame>
    suspend fun presence(steamId: String): SteamPresence
}

/**
 * Steam: точные сессии по смене gameid в профиле + ежедневные снимки playtime_forever.
 * Снимки — абсолютные значения с детерминированным id на (аккаунт, игра, местная дата),
 * поэтому два ПК, снявшие их в один день, пишут одну строку. Первый снимок аккаунта включает
 * все игры (и с нулём), чтобы у следующих была база для дельты.
 */
class SteamCollector(
    private val api: SteamApi,
    private val steamId: String,
    private val ingest: Ingest,
    private val sql: SqlPort,
    private val nowMs: () -> Long,
) : ActivityCollector {

    override val id = "steam:$steamId"
    override val kind = CollectorKind.CLOUD_POLL
    override fun leaseScopes() = listOf("steam:$steamId")

    val accountId: String = Ids.account("STEAM", steamId)

    private var openSession: Pair<Long, String>? = null
    private var lastSeenPlaying = 0L
    private var lastSnapshotDate: String? = null

    override fun interval(state: HostState): Duration = when {
        openSession != null -> 60.seconds
        state.onBattery -> 10.minutes
        else -> 2.minutes
    }

    override suspend fun start() {
        ingest.recoverOpenSessions(setOf(SessionSource.STEAM_PRESENCE))
    }

    override suspend fun collect() {
        val now = nowMs()
        val p = api.presence(steamId)
        ensureAccount(p)
        val current = openSession
        when {
            p.gameAppId != null && current?.first == p.gameAppId -> {
                lastSeenPlaying = now
                ingest.heartbeat(current.second, now, 0)
            }
            else -> {
                if (current != null) {
                    ingest.closeSession(current.second, lastSeenPlaying, null)
                    openSession = null
                    snapshot(force = true)
                }
                if (p.gameAppId != null) {
                    val gameId = ingest.ensureGame(GameKey(p.gameName ?: "App ${p.gameAppId}", steamAppId = p.gameAppId, coverUrl = coverUrl(p.gameAppId)))
                    val sessionId = ingest.openSession(SessionKind.GAME, SessionSource.STEAM_PRESENCE, now, gameId = gameId, rawLabel = p.gameName)
                    openSession = p.gameAppId to sessionId
                    lastSeenPlaying = now
                }
            }
        }
        snapshot(force = false)
    }

    /** Раз в местные сутки и после каждой сессии. */
    suspend fun snapshot(force: Boolean) {
        val now = nowMs()
        val date = Calendar.localDate(now, ingest.utcOffset(now).toInt()).toString()
        if (!force && date == lastSnapshotDate) return
        val games = api.ownedGames(steamId)
        val known = sql.query(
            "SELECT app_id, MAX(playtime_forever_min) FROM steam_playtime_snapshot WHERE account_id = ? AND is_deleted = 0 GROUP BY app_id",
            listOf(accountId),
        ) { it.long(0)!! to it.long(1)!! }.toMap()
        val baseline = known.isEmpty()
        val changed = games.filter { baseline || known[it.appId] == null || known[it.appId] != it.playtimeForeverMin }
        val yesterday = Calendar.localDate(now, ingest.utcOffset(now).toInt()).plusDays(-1).toString()
        for (g in changed) {
            val gameId = ingest.ensureGame(GameKey(g.name, steamAppId = g.appId, coverUrl = coverUrl(g.appId)))
            ingest.writerForCollectors.write {
                // Игра появилась после базового снимка (куплена недавно): нулевая точка за вчера,
                // иначе время первого дня не попало бы в дельты.
                if (!baseline && known[g.appId] == null && g.playtimeForeverMin > 0) {
                    upsert(
                        "steam_playtime_snapshot",
                        mapOf(
                            "id" to Ids.steamSnapshot(accountId, g.appId, yesterday), "account_id" to accountId, "app_id" to g.appId,
                            "game_id" to gameId, "local_date" to yesterday, "playtime_forever_min" to 0L, "captured_at" to now,
                        ),
                    )
                }
                upsert(
                    "steam_playtime_snapshot",
                    mapOf(
                        "id" to Ids.steamSnapshot(accountId, g.appId, date), "account_id" to accountId, "app_id" to g.appId,
                        "game_id" to gameId, "local_date" to date, "playtime_forever_min" to g.playtimeForeverMin,
                        "playtime_2weeks_min" to g.playtime2WeeksMin, "captured_at" to now,
                    ),
                )
            }
        }
        lastSnapshotDate = date
    }

    private fun ensureAccount(p: SteamPresence) {
        val exists = sql.query("SELECT 1 FROM integration_account WHERE id = ?", listOf(accountId)) { 1 }.isNotEmpty()
        if (exists) return
        ingest.writerForCollectors.write {
            upsert(
                "integration_account",
                mapOf("id" to accountId, "provider" to "STEAM", "external_user_id" to steamId, "display_name" to p.personaName, "avatar_url" to p.avatarUrl),
            )
        }
    }

    override suspend fun stop() {
        openSession?.let { ingest.closeSession(it.second, lastSeenPlaying, null) }
        openSession = null
    }

    companion object {
        fun coverUrl(appId: Long) = "https://cdn.cloudflare.steamstatic.com/steam/apps/$appId/library_600x900.jpg"
    }
}
