package app.yearbook.auth

import app.yearbook.core.SecureRandom
import app.yearbook.core.Hashing
import kotlin.io.encoding.Base64
import kotlin.random.Random

/** Параметры OAuth-провайдера. Client ID — от приложения пользователя (Spotify Dev Mode, MAL API). */
data class OAuthProvider(
    val name: String,
    val authorizeUrl: String,
    val tokenUrl: String,
    val clientId: String,
    val scopes: List<String>,
    /** MAL поддерживает только метод plain, Spotify — S256. */
    val challengeMethod: ChallengeMethod,
    val redirectUri: String,
) {
    enum class ChallengeMethod { S256, PLAIN }

    companion object {
        fun spotify(clientId: String, redirectUri: String) = OAuthProvider(
            "Spotify", "https://accounts.spotify.com/authorize", "https://accounts.spotify.com/api/token", clientId,
            listOf("user-read-recently-played", "user-read-currently-playing", "user-read-playback-state", "playlist-read-private"),
            ChallengeMethod.S256, redirectUri,
        )

        fun mal(clientId: String, redirectUri: String) = OAuthProvider(
            "MyAnimeList", "https://myanimelist.net/v1/oauth2/authorize", "https://myanimelist.net/v1/oauth2/token", clientId,
            emptyList(), ChallengeMethod.PLAIN, redirectUri,
        )
    }
}

data class PkcePair(val verifier: String, val challenge: String, val state: String)

data class Tokens(val accessToken: String, val refreshToken: String?, val expiresAtMs: Long) {
    fun isExpired(nowMs: Long, skewMs: Long = 60_000) = nowMs + skewMs >= expiresAtMs
}

object Pkce {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~"

    fun generate(method: OAuthProvider.ChallengeMethod, random: Random = SecureRandom): PkcePair {
        // 128 символов — максимум RFC 7636; MAL с методом plain требует длину 43–128.
        val verifier = (1..128).map { ALPHABET[random.nextInt(ALPHABET.length)] }.joinToString("")
        val challenge = when (method) {
            OAuthProvider.ChallengeMethod.S256 -> base64Url(Hashing.sha256(verifier.encodeToByteArray()))
            OAuthProvider.ChallengeMethod.PLAIN -> verifier
        }
        return PkcePair(verifier, challenge, base64Url(random.nextBytes(16)))
    }

    fun base64Url(bytes: ByteArray): String = Base64.UrlSafe.encode(bytes).trimEnd('=')

    fun authorizationUrl(p: OAuthProvider, pkce: PkcePair): String {
        val params = buildList {
            add("response_type" to "code")
            add("client_id" to p.clientId)
            add("redirect_uri" to p.redirectUri)
            add("code_challenge" to pkce.challenge)
            add("code_challenge_method" to if (p.challengeMethod == OAuthProvider.ChallengeMethod.S256) "S256" else "plain")
            add("state" to pkce.state)
            if (p.scopes.isNotEmpty()) add("scope" to p.scopes.joinToString(" "))
        }
        return p.authorizeUrl + "?" + params.joinToString("&") { (k, v) -> "$k=${encode(v)}" }
    }

    /** Разбор redirect: code при совпадении state, иначе ошибка (защита от CSRF). */
    fun parseRedirect(url: String, expectedState: String): Result<String> {
        val q = url.substringAfter('?', "").substringBefore('#')
        val params = q.split('&').filter { it.isNotEmpty() }.associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=', "")) }
        params["error"]?.let { return Result.failure(IllegalStateException("Провайдер отказал: $it")) }
        if (params["state"] != expectedState) return Result.failure(IllegalStateException("state не совпал"))
        return params["code"]?.let { Result.success(it) } ?: Result.failure(IllegalStateException("Нет code в ответе"))
    }

    fun encode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt().toChar()
            if (c.isLetterOrDigit() && c.code < 128 || c in "-._~") append(c)
            else append('%').append((b.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
        }
    }

    fun decode(s: String): String {
        val out = ArrayList<Byte>()
        var i = 0
        while (i < s.length) {
            when (val c = s[i]) {
                '%' -> { out += s.substring(i + 1, i + 3).toInt(16).toByte(); i += 3 }
                '+' -> { out += ' '.code.toByte(); i++ }
                else -> { out += c.toString().encodeToByteArray().toList(); i++ }
            }
        }
        return out.toByteArray().decodeToString()
    }
}
