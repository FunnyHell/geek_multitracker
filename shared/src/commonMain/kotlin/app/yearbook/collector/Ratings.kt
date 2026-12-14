package app.yearbook.collector

import app.yearbook.core.Ids
import app.yearbook.sql.SqlPort
import app.yearbook.sql.queryOne
import app.yearbook.sync.SyncWriter

/** Что оценивается: id сущности — mal_media.id для аниме и манги, game.id для игр. */
enum class RatedKind {
    ANIME, MANGA, GAME,
    /** Статус игры ([GameStatus.code] вместо оценки): та же таблица, поэтому синхронизируется и со старыми версиями. */
    GAME_STATUS,
}

/** Что с игрой: ставит пользователь, сама программа статус не меняет. [code] хранится в базе — не переиспользовать. */
enum class GameStatus(val code: Int, val title: String) {
    PLAYING(1, "Играю"), COMPLETED(2, "Пройдена"), ON_HOLD(3, "Отложена"), DROPPED(4, "Брошена"), PLANNED(5, "В планах");

    companion object {
        fun of(code: Int?) = entries.firstOrNull { it.code == code }
    }
}

/**
 * Свои оценки 1–10. Хранятся в локальной БД и синхронизируются между своими устройствами,
 * но никуда наружу не отправляются. 0 — без оценки (строка удаляется).
 */
class Ratings(private val sql: SqlPort, private val writer: SyncWriter) {

    fun idOf(kind: RatedKind, entityId: String) = Ids.v5("rating:${kind.name}:$entityId")

    fun all(kind: RatedKind): Map<String, Int> = sql.query(
        "SELECT entity_id, score FROM user_rating WHERE entity_kind = ? AND is_deleted = 0", listOf(kind.name),
    ) { it.string(0)!! to (it.long(1) ?: 0).toInt() }.toMap()

    fun get(kind: RatedKind, entityId: String): Int? = sql.queryOne(
        "SELECT score FROM user_rating WHERE id = ? AND is_deleted = 0", listOf(idOf(kind, entityId)),
    ) { it.long(0)?.toInt() }

    fun set(kind: RatedKind, entityId: String, score: Int) {
        val id = idOf(kind, entityId)
        writer.write {
            if (score <= 0) softDelete("user_rating", id)
            else upsert("user_rating", mapOf("id" to id, "entity_kind" to kind.name, "entity_id" to entityId, "score" to score.coerceIn(1, 10).toLong(), "is_deleted" to 0L))
        }
    }
}
