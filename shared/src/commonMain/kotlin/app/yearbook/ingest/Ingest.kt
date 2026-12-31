package app.yearbook.ingest

import app.yearbook.core.Ids
import app.yearbook.core.WallClock
import app.yearbook.core.normalizeTitle
import app.yearbook.domain.GamePlatform
import app.yearbook.domain.GenreDomain
import app.yearbook.domain.SessionKind
import app.yearbook.domain.SessionSource
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncWriter

/** Что известно об игре в момент обнаружения. */
data class GameKey(
    val title: String,
    val platform: GamePlatform = GamePlatform.PC,
    val steamAppId: Long? = null,
    val igdbId: Long? = null,
    val coverUrl: String? = null,
    /**
     * Под каким ещё названием игра могла завестись раньше: имя папки Steam, когда манифест не нашёлся.
     * Такая запись без appid сводится с этой игрой, чтобы не было дубля.
     */
    val aliasTitle: String? = null,
)

data class GameMetadata(
    val igdbId: Long? = null,
    val rawgId: Long? = null,
    val title: String? = null,
    val coverUrl: String? = null,
    val releaseYear: Int? = null,
    val developer: String? = null,
    val genres: List<String> = emptyList(),
)

/**
 * Единая точка записи данных коллекторов. Вся запись — через [SyncWriter] (журнал изменений),
 * идентичность облачных сущностей — детерминированные id.
 */
class Ingest(
    private val sql: SqlPort,
    private val writer: SyncWriter,
    private val clock: WallClock,
) {
    val deviceId: String get() = writer.deviceId

    // ---------- Игры ----------

    /**
     * Находит каноническую игру или создаёт новую. Порядок поиска: steam appid → igdb id → (платформа, название).
     * id новой игры — от лучшего известного ключа, поэтому два устройства, впервые увидевшие игру
     * одинаковым способом, создадут одну и ту же строку.
     */
    fun ensureGame(key: GameKey): String {
        val normalized = normalizeTitle(key.title)
        val existing = key.steamAppId?.let { findGame("steam_app_id = ?", listOf(it)) }
            ?: key.igdbId?.let { findGame("igdb_id = ?", listOf(it)) }
            ?: findGame("platform = ? AND normalized_title = ?", listOf(key.platform.name, normalized))
        val alias = key.aliasTitle?.takeIf { key.steamAppId != null }?.let { a ->
            sql.queryOne(
                "SELECT id FROM game WHERE platform = ? AND normalized_title = ? AND steam_app_id IS NULL " +
                    "AND merged_into_id IS NULL AND is_deleted = 0 AND id <> ? LIMIT 1",
                listOf(key.platform.name, normalizeTitle(a), existing ?: ""),
            ) { it.string(0) }
        }
        if (existing == null && alias != null) {
            fillMissing(alias, key)
            return alias
        }
        if (existing != null) {
            if (key.steamAppId != null || key.coverUrl != null) fillMissing(existing, key)
            if (alias != null) mergeInto(alias, existing)
            return existing
        }
        val id = when {
            key.igdbId != null -> Ids.gameByIgdb(key.igdbId)
            key.steamAppId != null -> Ids.gameBySteam(key.steamAppId)
            else -> Ids.gameByTitle(key.platform.name, normalized)
        }
        writer.write {
            upsert(
                "game",
                mapOf(
                    "id" to id, "title" to key.title, "normalized_title" to normalized, "platform" to key.platform.name,
                    "steam_app_id" to key.steamAppId, "igdb_id" to key.igdbId, "cover_url" to key.coverUrl,
                ),
            )
        }
        return id
    }

    private fun findGame(where: String, args: List<Any?>): String? =
        sql.queryOne("SELECT COALESCE(merged_into_id, id) FROM game WHERE $where AND is_deleted = 0 LIMIT 1", args) { it.string(0) }

    /** Дубль [from] сливается с [into]: его сессии и оценки дальше считаются за [into] (как при слиянии по IGDB). */
    private fun mergeInto(from: String, into: String) {
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("game")!!, from) ?: return
        writer.write { upsert("game", LinkedHashMap(row).apply { put("merged_into_id", into) }) }
    }

    private fun fillMissing(id: String, key: GameKey) {
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("game")!!, id) ?: return
        val patch = LinkedHashMap<String, Any?>(row)
        var changed = false
        if (row["steam_app_id"] == null && key.steamAppId != null) { patch["steam_app_id"] = key.steamAppId; changed = true }
        if (row["cover_url"] == null && key.coverUrl != null) { patch["cover_url"] = key.coverUrl; changed = true }
        if (changed) writer.write { upsert("game", patch) }
    }

    /**
     * Применяет найденные метаданные. Если игра с таким IGDB id уже есть под другим id
     * (например, создана на другом устройстве по названию), текущая помечается merged_into_id.
     */
    fun applyMetadata(gameId: String, meta: GameMetadata) {
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("game")!!, gameId) ?: return
        val target = meta.igdbId?.let { igdb ->
            sql.queryOne("SELECT id FROM game WHERE igdb_id = ? AND id <> ? AND merged_into_id IS NULL AND is_deleted = 0", listOf(igdb, gameId)) {
                it.string(0)
            }
        }
        writer.write {
            if (target != null) {
                upsert("game", LinkedHashMap(row).apply { put("merged_into_id", target) })
            } else {
                upsert(
                    "game",
                    LinkedHashMap(row).apply {
                        meta.igdbId?.let { put("igdb_id", it) }
                        meta.rawgId?.let { put("rawg_id", it) }
                        if (row["cover_url"] == null) meta.coverUrl?.let { put("cover_url", it) }
                        meta.releaseYear?.let { put("release_year", it.toLong()) }
                        meta.developer?.let { put("developer", it) }
                    },
                )
            }
            val canonical = target ?: gameId
            for (g in meta.genres) {
                val genreId = genreUpsert(GenreDomain.GAME, g)
                upsert("game_genre", mapOf("id" to Ids.link("game-genre", canonical, genreId), "game_id" to canonical, "genre_id" to genreId))
            }
        }
    }

    fun gamesWithoutMetadata(limit: Int): List<Pair<String, String>> =
        sql.query(
            "SELECT id, title FROM game WHERE igdb_id IS NULL AND rawg_id IS NULL AND merged_into_id IS NULL AND is_deleted = 0 LIMIT ?",
            listOf(limit.toLong()),
        ) { it.string(0)!! to it.string(1)!! }

    fun SyncWriter.WriteScope.genreUpsert(domain: GenreDomain, name: String): String {
        val normalized = normalizeTitle(name)
        val id = Ids.genre(domain.name, normalized)
        upsert("genre", mapOf("id" to id, "domain" to domain.name, "name" to name.trim()))
        return id
    }

    // ---------- Сессии ----------

    fun openSession(
        kind: SessionKind, source: SessionSource, startedAt: Long,
        gameId: String? = null, appId: String? = null, habitId: String? = null, rawLabel: String? = null,
    ): String {
        val id = Ids.v7(startedAt)
        writer.write {
            upsert(
                "activity_session",
                mapOf(
                    "id" to id, "kind" to kind.name, "source" to source.name, "game_id" to gameId, "app_id" to appId,
                    "habit_id" to habitId, "started_at" to startedAt, "utc_offset_min" to clock.utcOffsetMinutes(startedAt).toLong(),
                    "raw_label" to rawLabel,
                ),
            )
        }
        heartbeat(id, startedAt, 0)
        return id
    }

    /** Пульс пишется только локально: частые обновления не раздувают журнал синхронизации. */
    fun heartbeat(sessionId: String, lastSeenAt: Long, activeMs: Long) {
        sql.execute(
            "INSERT INTO session_heartbeat(session_id, last_seen_at, active_ms) VALUES (?, ?, ?) " +
                "ON CONFLICT(session_id) DO UPDATE SET last_seen_at = excluded.last_seen_at, active_ms = excluded.active_ms",
            listOf(sessionId, lastSeenAt, activeMs),
        )
    }

    fun closeSession(sessionId: String, endedAt: Long, activeMs: Long?) {
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("activity_session")!!, sessionId) ?: return
        writer.write {
            upsert(
                "activity_session",
                LinkedHashMap(row).apply {
                    put("ended_at", maxOf(endedAt, row["started_at"] as Long))
                    if (activeMs != null) put("active_ms", activeMs)
                },
            )
        }
        sql.execute("DELETE FROM session_heartbeat WHERE session_id = ?", listOf(sessionId))
    }

    /**
     * После аварийного завершения: открытые сессии этого устройства от указанных источников закрываются
     * по последнему пульсу. Вызывается при старте коллектора.
     */
    fun recoverOpenSessions(sources: Set<SessionSource>): Int {
        val open = sql.query(
            "SELECT s.id, COALESCE(h.last_seen_at, s.started_at), h.active_ms FROM activity_session s " +
                "LEFT JOIN session_heartbeat h ON h.session_id = s.id " +
                "WHERE s.device_id = ? AND s.ended_at IS NULL AND s.is_deleted = 0 AND s.source IN (${sources.joinToString { "?" }})",
            listOf(writer.deviceId) + sources.map { it.name },
        ) { Triple(it.string(0)!!, it.long(1)!!, it.long(2)) }
        open.forEach { (id, lastSeen, active) -> closeSession(id, lastSeen, active) }
        return open.size
    }

    fun utcOffset(atMs: Long): Long = clock.utcOffsetMinutes(atMs).toLong()

    /** Для коллекторов и сервисов, пишущих напрямую (в т. ч. из платформенных модулей). */
    val writerForCollectors: SyncWriter get() = writer
    val sqlForCollectors: SqlPort get() = sql
}
