package app.yearbook.account

import app.yearbook.Settings
import app.yearbook.auth.CredentialVault
import app.yearbook.auth.OAuthProvider
import app.yearbook.auth.TokenManager
import app.yearbook.sql.queryOne
import app.yearbook.sync.ByteWriter
import app.yearbook.sync.RelayConfig
import app.yearbook.testing.JdbcSqlPort
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionSyncTest {
    private var now = 1_000_000L
    private val config = RelayConfig("http://server", ByteArray(32) { it.toByte() })

    private class Server : ConnectionStore {
        var version = 0L
        var blob: String? = null
        /** Выполнить перед ближайшей записью: другое устройство успело раньше. */
        var before: (suspend () -> Unit)? = null
        override suspend fun loadVault() = RemoteVault(version, blob)
        override suspend fun saveVault(expected: Long, blob: String): Boolean {
            before?.let { before = null; it() }
            if (expected != version) return false
            version++; this.blob = blob
            return true
        }
    }

    private class Vault : CredentialVault {
        val m = mutableMapOf<String, ByteArray>()
        var broken = false
        override fun load(key: String) = if (broken) null else m[key]
        override fun save(key: String, value: ByteArray) { if (!broken) m[key] = value }
        override fun delete(key: String) { m.remove(key) }
    }

    private inner class Device(server: ConnectionStore, builtInId: String? = "shared-id", cfg: RelayConfig = config) {
        val sql = JdbcSqlPort.withSchema()
        val vault = Vault()
        val settings = Settings(sql)
        val sync: ConnectionSync = ConnectionSync(server, { cfg }, vault, settings, sql, { now }) {
            settings[if (it == ConnectionSync.SPOTIFY) Settings.SPOTIFY_CLIENT_ID else Settings.MAL_CLIENT_ID] ?: builtInId
        }
        fun steam(key: String) = vault.save(Settings.SECRET_STEAM_KEY, key.encodeToByteArray())
        val steam get() = vault.load(Settings.SECRET_STEAM_KEY)?.decodeToString()
        fun spotify(access: String, refresh: String, expires: Long) =
            vault.save("oauth:Spotify", ByteWriter().apply { string(access); string(refresh); long64(expires) }.toByteArray())
        val spotify get() = vault.load("oauth:Spotify")?.let { TokenManager.decode(it).accessToken }
    }

    @Test
    fun keysReachOtherDeviceAndStayEncrypted() = runBlocking {
        val server = Server(); val pc = Device(server, builtInId = "pc-id"); val phone = Device(server)
        pc.settings[Settings.STEAM_ID] = "7656"
        pc.steam("STEAM-SECRET"); pc.spotify("a1", "r1", now + 5000)
        assertEquals(setOf("Steam", "Spotify"), pc.sync.sync().sent)
        var reloads = 0
        phone.sync.onChanged = { reloads++ }
        assertEquals(setOf("Steam", "Spotify"), phone.sync.sync().received)
        assertEquals("STEAM-SECRET", phone.steam)
        assertEquals("7656", phone.settings[Settings.STEAM_ID])
        assertEquals("a1", phone.spotify)
        assertEquals("pc-id", phone.settings[Settings.SPOTIFY_CLIENT_ID], "вход работает только со своим Client ID")
        assertEquals(1, reloads)

        // Дальше — тишина: никто ничего не пересылает по кругу.
        val v = server.version
        repeat(2) { pc.sync.sync(); phone.sync.sync() }
        assertEquals(v, server.version)
        assertEquals(1, reloads)

        val raw = kotlin.io.encoding.Base64.decode(server.blob!!).decodeToString()
        assertTrue("STEAM" !in raw && "steam" !in raw, "на сервере только шифротекст")
        val leaked = phone.sql.queryOne("SELECT COUNT(*) FROM local_state WHERE value LIKE '%SECRET%'", emptyList()) { it.long(0) }
        assertEquals(0L, leaked, "сам ключ не попадает в базу и её копии")
    }

    @Test
    fun disconnectIsSharedButLostKeyIsRestored() = runBlocking {
        val server = Server(); val pc = Device(server); val phone = Device(server)
        pc.steam("k1"); pc.spotify("a1", "r1", now + 5000); pc.sync.sync(); phone.sync.sync()

        // Хранилище на телефоне не открылось или потеряло ключ — это не отключение.
        phone.vault.broken = true
        runCatching { phone.sync.sync() }
        phone.vault.broken = false
        phone.vault.delete(Settings.SECRET_STEAM_KEY)
        phone.sync.sync(); pc.sync.sync()
        assertEquals("k1", pc.steam); assertEquals("k1", phone.steam)

        now += 10
        phone.sync.disconnect(ConnectionSync.STEAM)
        assertEquals(setOf("Steam"), pc.sync.sync().removed)
        assertNull(pc.steam)
        assertEquals("a1", pc.spotify, "остальное не тронуто")

        // Подключили снова — снова у всех.
        now += 10
        pc.steam("k2"); pc.sync.sync(); phone.sync.sync()
        assertEquals("k2", phone.steam)

        // Автоматическое обновление входа не отменяет отключение.
        now += 10
        phone.sync.disconnect(ConnectionSync.SPOTIFY)
        now += 10
        pc.spotify("a2", "r2", now + 9000)
        pc.sync.sync()
        assertNull(pc.spotify)
    }

    @Test
    fun simultaneousChangesAreMerged() = runBlocking {
        val server = Server(); val pc = Device(server); val phone = Device(server)
        pc.spotify("a1", "r1", now + 100); pc.sync.sync(); phone.sync.sync()
        pc.steam("from-pc")
        phone.vault.save("tmdb.apiKey", "from-phone".encodeToByteArray())
        server.before = { phone.sync.sync() }
        pc.sync.sync(); phone.sync.sync()
        assertEquals("from-pc", phone.steam)
        assertEquals("from-phone", pc.vault.load("tmdb.apiKey")?.decodeToString())

        // Оба обновили один вход: остаётся более свежий, даже если о нём сообщили раньше.
        phone.spotify("fresh", "r3", now + 9000); phone.sync.sync()
        now += 10
        pc.spotify("older", "r2", now + 100); pc.sync.sync()
        assertEquals("fresh", pc.spotify)
    }

    @Test
    fun newcomerTakesAccountValuesAndOffSwitchIsLocal() = runBlocking {
        val server = Server(); val pc = Device(server); val phone = Device(server)
        pc.steam("account"); pc.sync.sync()
        phone.steam("own"); phone.vault.save("tmdb.apiKey", "t".encodeToByteArray())
        phone.sync.sync(); pc.sync.sync()
        assertEquals("account", phone.steam)
        assertNotNull(pc.vault.load("tmdb.apiKey"), "чего в аккаунте не было — добавляется")

        phone.sync.enabled = false
        phone.sync.disconnect(ConnectionSync.STEAM)
        pc.sync.sync()
        assertEquals("account", pc.steam, "выключенный обмен: отключение только здесь")
        phone.sync.enabled = true
        phone.sync.sync()
        assertEquals("account", phone.steam)

        // Чужой ключ: запись не читается и не затирается.
        val blob = server.blob
        val stranger = Device(server, cfg = RelayConfig("http://server", ByteArray(32) { 7 }))
        stranger.steam("x")
        assertTrue(runCatching { stranger.sync.sync() }.isFailure)
        assertEquals(blob, server.blob)
    }

    /** Одноразовый refresh_token: оба устройства работают по очереди и одновременно, никто не «вылетает». */
    @Test
    fun rotatingRefreshTokenSurvivesOnBothDevices() = runBlocking {
        val server = Server(); val pc = Device(server); val phone = Device(server)
        var valid = "r1"; var n = 1; var refreshes = 0
        val http = HttpClient(MockEngine { req ->
            val sent = req.body.toByteArray().decodeToString()
            if ("refresh_token=$valid&" !in "$sent&") respond("""{"error":"invalid_grant"}""", HttpStatusCode.BadRequest)
            else { n++; refreshes++; valid = "r$n"; respond("""{"access_token":"a$n","refresh_token":"r$n","expires_in":3600}""") }
        })
        val provider = OAuthProvider.spotify("shared-id", "x")
        fun manager(d: Device, share: Boolean = true) = TokenManager(http, d.vault, provider, { now }, if (share) ({ d.sync.sync(); Unit }) else null)
        pc.spotify("a1", "r1", now + 3_600_000); pc.sync.sync(); phone.sync.sync()

        repeat(3) {
            now += 4_000_000
            val a = manager(pc).accessToken()
            assertEquals(a, manager(phone).accessToken(), "второе устройство берёт готовый вход")
        }
        assertEquals(3, refreshes)

        // Телефон обновил вход ровно между сверкой ПК и его запросом: ПК получает отказ и берёт вход телефона.
        now += 4_000_000
        var first = true
        val racing = TokenManager(http, pc.vault, provider, { now }, { if (first) { first = false; manager(phone).accessToken() } else pc.sync.sync() })
        assertEquals("a5", racing.accessToken())
        assertEquals(4, refreshes)
    }
}
