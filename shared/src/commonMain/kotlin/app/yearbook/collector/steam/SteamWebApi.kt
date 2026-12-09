package app.yearbook.collector.steam

import app.yearbook.net.Http.jsonOrThrow
import app.yearbook.net.get
import app.yearbook.net.list
import app.yearbook.net.long
import app.yearbook.net.str
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.parameter

/**
 * Steam Web API с ключом пользователя (https://steamcommunity.com/dev/apikey).
 * gameid в GetPlayerSummaries виден, только если в настройках приватности профиля открыта «Игровая информация».
 */
class SteamWebApi(private val http: HttpClient, private val apiKey: () -> String) : SteamApi {

    override suspend fun ownedGames(steamId: String): List<SteamOwnedGame> {
        val root = http.get("$BASE/IPlayerService/GetOwnedGames/v1/") {
            parameter("key", apiKey())
            parameter("steamid", steamId)
            parameter("include_appinfo", 1)
            parameter("include_played_free_games", 1)
            parameter("format", "json")
        }.jsonOrThrow("Steam")
        return root["response"]["games"].list.mapNotNull { g ->
            SteamOwnedGame(
                appId = g["appid"].long ?: return@mapNotNull null,
                name = g["name"].str ?: "App ${g["appid"].long}",
                playtimeForeverMin = g["playtime_forever"].long ?: 0,
                playtime2WeeksMin = g["playtime_2weeks"].long,
            )
        }
    }

    override suspend fun presence(steamId: String): SteamPresence {
        val root = http.get("$BASE/ISteamUser/GetPlayerSummaries/v2/") {
            parameter("key", apiKey())
            parameter("steamids", steamId)
        }.jsonOrThrow("Steam")
        val p = root["response"]["players"][0] ?: error("Steam: профиль $steamId не найден")
        return SteamPresence(
            personaName = p["personaname"].str ?: steamId,
            avatarUrl = p["avatarfull"].str,
            gameAppId = p["gameid"].str?.toLongOrNull(),
            gameName = p["gameextrainfo"].str,
        )
    }

    /** Ссылка вида steamcommunity.com/id/<имя> → SteamID64. */
    suspend fun resolveVanity(name: String): String? {
        val root = http.get("$BASE/ISteamUser/ResolveVanityURL/v1/") {
            parameter("key", apiKey())
            parameter("vanityurl", name)
        }.jsonOrThrow("Steam")
        return root["response"]["steamid"].str
    }

    /** Жанры и год для обогащения каталога (Store API без ключа, мягкий лимит ~200 запросов за 5 минут). */
    suspend fun storeDetails(appId: Long): Pair<List<String>, Int?> {
        val root = http.get("https://store.steampowered.com/api/appdetails") {
            parameter("appids", appId)
            parameter("l", "english")
        }.jsonOrThrow("Steam Store")
        val data = root[appId.toString()]["data"]
        val genres = data["genres"].list.mapNotNull { it["description"].str }
        val year = data["release_date"]["date"].str?.let { Regex("(\\d{4})").find(it)?.value?.toInt() }
        return genres to year
    }

    companion object {
        const val BASE = "https://api.steampowered.com"
    }
}
