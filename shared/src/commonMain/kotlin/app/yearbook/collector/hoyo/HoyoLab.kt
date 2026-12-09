package app.yearbook.collector.hoyo

import app.yearbook.auth.CredentialVault
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.serialization.json.Json

/** Карточка игры из HoYoLAB: ник, уровень, сервер и счётчики (дни активности, достижения, сундуки…). */
data class HoyoRecord(val game: String, val nickname: String, val level: Int, val region: String, val stats: List<Pair<String, String>>)

/**
 * HoYoLAB по cookie `ltoken_v2` + `ltuid_v2`, которые пользователь сам копирует из браузера (F12 → Application → Cookies).
 * Мы их не извлекаем — только храним в защищённом хранилище и отправляем на hoyolab.com.
 */
class HoyoLab(private val http: HttpClient, private val vault: CredentialVault) {
    companion object {
        const val LTOKEN = "hoyolab.ltoken_v2"
        const val LTUID = "hoyolab.ltuid_v2"
    }

    val configured: Boolean get() = vault.load(LTOKEN) != null && vault.load(LTUID) != null

    suspend fun records(): List<HoyoRecord> {
        val token = vault.load(LTOKEN)?.decodeToString()?.trim() ?: error("нет ltoken_v2")
        val uid = vault.load(LTUID)?.decodeToString()?.trim() ?: error("нет ltuid_v2")
        val r = http.get("https://bbs-api-os.hoyolab.com/game_record/card/wapi/getGameRecordCard?uid=$uid") {
            header("Cookie", "ltoken_v2=$token; ltuid_v2=$uid")
            header("x-rpc-language", "ru-ru")
            header("Referer", "https://act.hoyolab.com/")
        }
        val j = Json.parseToJsonElement(r.bodyAsText())
        val code = j["retcode"].long ?: -1
        if (code == -100L || code == 10001L) error("cookie не подошли или устарели — скопируйте заново")
        if (code != 0L) error("HoYoLAB: ${j["message"].str ?: code}")
        return j["data"]["list"].list.map { g ->
            HoyoRecord(
                g["game_name"].str.orEmpty(), g["nickname"].str.orEmpty(), (g["level"].long ?: 0).toInt(), g["region_name"].str.orEmpty(),
                g["data"].list.mapNotNull { d -> d["name"].str?.let { it to d["value"].str.orEmpty() } },
            )
        }
    }
}
