package app.yearbook.collector

import app.yearbook.collector.process.AcfParser
import app.yearbook.collector.process.GameRecognizer
import app.yearbook.collector.process.Presets
import app.yearbook.collector.process.ProcessCollector
import app.yearbook.collector.process.ProcessProbe
import app.yearbook.collector.process.ProcessSnapshot
import app.yearbook.collector.process.Recognition
import app.yearbook.collector.process.RunningProcess
import app.yearbook.collector.process.SteamInstall
import app.yearbook.collector.process.SteamLibraryIndex
import app.yearbook.collector.process.WindowInfo
import app.yearbook.core.FixedOffsetClock
import app.yearbook.domain.GamePlatform
import app.yearbook.ingest.GameKey
import app.yearbook.ingest.Ingest
import app.yearbook.sql.queryOne
import app.yearbook.sync.DeviceIdentity
import app.yearbook.sync.SyncWriter
import app.yearbook.testing.JdbcSqlPort
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProcessCollectorTest {

    private val steam = mapOf("elden ring" to SteamInstall(1245620, "ELDEN RING", "ELDEN RING"))

    private fun recognize(name: String, path: String? = null, vararg titles: String) =
        GameRecognizer(emptyList(), { _, dir -> steam[dir.lowercase()] }).recognize(RunningProcess(1, name, path), titles.toList())

    @Test
    fun presetsRecognizeHoyoverseAndKuroGames() {
        assertEquals("Genshin Impact", (recognize("GenshinImpact.exe") as Recognition.Game).label)
        assertEquals("Honkai: Star Rail", (recognize("StarRail.exe") as Recognition.Game).label)
        assertEquals("Silver Palace", (recognize("SilverPalaceClient-Win64-Shipping.exe") as Recognition.Game).label, "путь игры Windows не отдаёт")
        assertEquals("Petit Planet", (recognize("PetitPlanet.exe") as Recognition.Game).label)
        val wuwa = recognize("Client-Win64-Shipping.exe", "D:\\Games\\Wuthering Waves\\Wuthering Waves Game\\Client\\Binaries\\Win64\\Client-Win64-Shipping.exe")
        assertEquals("Wuthering Waves", (wuwa as Recognition.Game).label)
        // Тот же exe другой Unreal-игры не должен стать Wuthering Waves.
        assertNull(recognize("Client-Win64-Shipping.exe", "D:\\Games\\Other\\Client-Win64-Shipping.exe"))
    }

    @Test
    fun emulatorTitlesAreParsed() {
        fun emu(name: String, title: String) = (recognize(name, null, title) as? Recognition.Game)?.let { it.label to it.key.platform }
        assertEquals("Shadow of the Colossus" to GamePlatform.PS2, emu("pcsx2-qt.exe", "Shadow of the Colossus [SCUS-97472]"))
        assertEquals("Demon's Souls" to GamePlatform.PS3, emu("rpcs3.exe", "FPS: 30.00 | Vulkan | 0.0.34 | Demon's Souls [BLUS30443]"))
        assertEquals(
            "The Legend of Zelda: Tears of the Kingdom" to GamePlatform.SWITCH,
            emu("Ryujinx.exe", "Ryujinx 1.1.1376 - The Legend of Zelda: Tears of the Kingdom v1.2.1 (0100F2C0115B6000) (64-bit)"),
        )
        assertEquals("Metroid Dread" to GamePlatform.SWITCH, emu("citron.exe", "citron | 0.6.1 | Metroid Dread (64-bit) | v2.1.0 | NVIDIA"))
        assertEquals(Recognition.Ignored, recognize("pcsx2-qt.exe", null, "PCSX2 v2.2.0"))
        assertEquals(Recognition.Ignored, recognize("duckstation-qt.exe", null, "DuckStation"))
    }

    @Test
    fun steamGamesAreFoundByLibraryPath() {
        val g = recognize("eldenring.exe", "C:/SteamLibrary/steamapps/common/ELDEN RING/Game/eldenring.exe", "ELDEN RING™") as Recognition.Game
        assertEquals(1245620L, g.key.steamAppId)
        assertEquals("ELDEN RING", g.label)
        assertEquals(Recognition.Ignored, recognize("steamwebhelper.exe", "C:/Steam/bin/cef/steamwebhelper.exe", "Steam"))
    }

    @Test
    fun steamLibraryIsFoundFromGamePathAndRereadOnMiss() {
        // Steam стоит не в Program Files: корни пустые, библиотеку выдаёт путь игры.
        val files = HashMap<String, String>()
        var now = 0L
        var scans = 0
        val index = SteamLibraryIndex(
            roots = { listOf("C:\\Program Files (x86)\\Steam") },
            read = { files[it] },
            list = { dir -> scans++; files.keys.filter { it.startsWith("$dir/") }.map { it.removePrefix("$dir/") } },
            nowMs = { now },
        )
        files["D:/Games/Steam/steamapps/appmanifest_1245620.acf"] = "\"appid\" \"1245620\"\n\"name\" \"ELDEN RING\"\n\"installdir\" \"ELDEN RING\""
        assertEquals(1245620L, index.find("D:\\Games\\Steam", "elden ring")?.appId)

        // Игру только что поставили: манифест появился после чтения списка.
        files["D:/Games/Steam/steamapps/appmanifest_1086940.acf"] = "\"appid\" \"1086940\"\n\"name\" \"Baldur's Gate 3\"\n\"installdir\" \"Baldurs Gate 3\""
        now += 10_000
        assertNull(index.find("D:/Games/Steam", "Baldurs Gate 3"), "перечитывать не чаще раза в минуту")
        now += 60_000
        assertEquals("Baldur's Gate 3", index.find("D:/Games/Steam", "Baldurs Gate 3")?.name)
        val before = scans
        now += 1_000
        index.find("D:/Games/Steam", "Baldurs Gate 3")
        assertEquals(before, scans, "найденное не перечитывается")
    }

    @Test
    fun folderNamedDuplicateIsMergedIntoSteamGame() {
        val sql = JdbcSqlPort.withSchema()
        val now = 0L
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
        val ingest = Ingest(sql, writer, FixedOffsetClock(0) { now })
        // Раньше манифест не нашёлся — игра завелась по имени папки; потом Steam presence завёл настоящую.
        val byFolder = ingest.ensureGame(GameKey("Baldurs Gate 3"))
        val steamGame = ingest.ensureGame(GameKey("Baldur's Gate 3", steamAppId = 1086940))
        val found = ingest.ensureGame(GameKey("Baldur's Gate 3", steamAppId = 1086940, aliasTitle = "Baldurs Gate 3"))
        assertEquals(steamGame, found)
        assertEquals(steamGame, sql.queryOne("SELECT merged_into_id FROM game WHERE id = ?", listOf(byFolder)) { it.string(0) })

        // Steam-игры ещё нет: запись по папке сама получает appid, новой не заводится.
        val other = ingest.ensureGame(GameKey("Hollow Knight Silksong"))
        assertEquals(other, ingest.ensureGame(GameKey("Hollow Knight: Silksong", steamAppId = 1030300, aliasTitle = "Hollow Knight Silksong")))
        assertEquals(1030300L, sql.queryOne("SELECT steam_app_id FROM game WHERE id = ?", listOf(other)) { it.long(0) })
    }

    @Test
    fun acfManifestIsParsed() {
        val acf = """
            "AppState"
            {
                "appid"		"1245620"
                "name"		"ELDEN RING"
                "installdir"		"ELDEN RING"
            }
        """.trimIndent()
        assertEquals(SteamInstall(1245620, "ELDEN RING", "ELDEN RING"), AcfParser.parse(acf))
        assertEquals(listOf("C:\\Program Files (x86)\\Steam", "D:\\SteamLibrary"),
            AcfParser.libraryFolders("\"0\" { \"path\" \"C:\\\\Program Files (x86)\\\\Steam\" } \"1\" { \"path\" \"D:\\\\SteamLibrary\" }"))
    }

    private class FakeProbe : ProcessProbe {
        var snapshot = ProcessSnapshot(emptyList(), emptyList(), null, 0)
        override fun snapshot() = snapshot
    }

    @Test
    fun sessionizerTracksFocusGraceAndClose() {
        val sql = JdbcSqlPort.withSchema()
        var now = 1_000_000L
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
        val ingest = Ingest(sql, writer, FixedOffsetClock(180) { now })
        val probe = FakeProbe()
        val collector = ProcessCollector(probe, ingest, sql, { now }, graceMs = 90_000)
        val genshin = RunningProcess(42, "GenshinImpact.exe", "C:/Genshin/GenshinImpact.exe")

        probe.snapshot = ProcessSnapshot(listOf(genshin), listOf(WindowInfo(42, "Genshin Impact")), foregroundPid = 42, idleMs = 0)
        collector.tick(probe.snapshot)
        repeat(4) { now += 15_000; collector.tick(probe.snapshot) }          // 60 c в фокусе
        probe.snapshot = probe.snapshot.copy(foregroundPid = 7)
        repeat(2) { now += 15_000; collector.tick(probe.snapshot) }          // 30 c в фоне
        probe.snapshot = probe.snapshot.copy(foregroundPid = 42, idleMs = 10 * 60_000)
        now += 15_000; collector.tick(probe.snapshot)                       // AFK
        val lastSeen = now
        probe.snapshot = ProcessSnapshot(emptyList(), emptyList(), null, 0)
        now += 30_000; collector.tick(probe.snapshot)                        // пропала, ждём
        assertTrue(collector.gameRunning)
        now += 70_000; collector.tick(probe.snapshot)                        // грейс истёк
        assertTrue(!collector.gameRunning)

        val row = sql.query("SELECT started_at, ended_at, active_ms, raw_label FROM activity_session") {
            listOf(it.long(0), it.long(1), it.long(2), it.string(3))
        }.single()
        assertEquals(listOf<Any?>(1_000_000L, lastSeen, 60_000L, "Genshin Impact"), row)
        assertEquals(0L, sql.query("SELECT COUNT(*) FROM session_heartbeat") { it.long(0)!! }.first())
    }

    @Test
    fun restartWithinGraceContinuesSameSession() {
        val sql = JdbcSqlPort.withSchema()
        var now = 0L
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
        val collector = ProcessCollector(FakeProbe(), Ingest(sql, writer, FixedOffsetClock(0) { now }), sql, { now })
        val on = ProcessSnapshot(listOf(RunningProcess(1, "StarRail.exe", null)), emptyList(), null, null)
        val off = ProcessSnapshot(emptyList(), emptyList(), null, null)
        collector.tick(on); now += 30_000; collector.tick(off); now += 30_000; collector.tick(on)
        assertEquals(1L, sql.query("SELECT COUNT(*) FROM activity_session") { it.long(0)!! }.first())
    }

    @Test
    fun mergedGameIsNotReusedFromCache() {
        val sql = JdbcSqlPort.withSchema()
        var now = 0L
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
        val ingest = Ingest(sql, writer, FixedOffsetClock(0) { now })
        val collector = ProcessCollector(FakeProbe(), ingest, sql, { now })
        val on = ProcessSnapshot(listOf(RunningProcess(1, "StarRail.exe", null)), emptyList(), null, null)
        val off = ProcessSnapshot(emptyList(), emptyList(), null, null)
        collector.tick(on); now += 60_000; collector.tick(off); now += 120_000; collector.tick(off)
        val first = sql.query("SELECT game_id FROM activity_session") { it.string(0)!! }.single()

        // Метаданные нашли дубль, и игру слили с другой (то же делает синхронизация с другого устройства).
        now += 1_000
        val target = ingest.ensureGame(GameKey("Honkai Star Rail (дубль)"))
        val row = SyncWriter.readRow(sql, app.yearbook.sync.SyncSchema.table("game")!!, first)!!
        writer.write { upsert("game", LinkedHashMap(row).apply { put("merged_into_id", target) }) }

        now += 60_000; collector.tick(on)
        val second = sql.query("SELECT game_id FROM activity_session ORDER BY started_at DESC LIMIT 1") { it.string(0)!! }.single()
        assertEquals(target, second, "новая сессия идёт в игру, с которой слили, а не в старую из кэша")
    }

    @Test
    fun userRuleOverridesAndIgnores() {
        val rules = listOf(
            app.yearbook.collector.process.GameRule(
                "u1", 10, app.yearbook.domain.GameMatchKind.WINDOW_TITLE_REGEX, "^Minecraft\\* ([\\d.]+)", gameTitle = "Minecraft",
            ),
            app.yearbook.collector.process.GameRule("u2", 10, app.yearbook.domain.GameMatchKind.PROCESS_NAME, "StarRail.exe", isIgnore = true),
        )
        val r = GameRecognizer(rules)
        assertEquals("Minecraft", (r.recognize(RunningProcess(1, "javaw.exe", null), listOf("Minecraft* 1.21.4")) as Recognition.Game).label)
        assertEquals(Recognition.Ignored, r.recognize(RunningProcess(2, "StarRail.exe", null), emptyList()))
        assertTrue(Presets.games.isNotEmpty())
    }

    @Test
    fun userChosenDesktopAppsBecomeHabitAndAppSessions() {
        val sql = JdbcSqlPort.withSchema()
        var now = 1_000_000L
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { now }) { now }
        val ingest = Ingest(sql, writer, FixedOffsetClock(0) { now })
        val habitId = app.yearbook.habits.HabitService(sql, ingest, { now }).createHabit(
            "Заметки", app.yearbook.domain.HabitCategory.PROJECT, app.yearbook.domain.HabitUnit.TIME, 0xFF00FF00, "projects", null,
        )
        writer.write {
            upsert("tracked_app", mapOf("id" to "a1", "package_name" to "exe:obsidian.exe", "label" to "Obsidian", "category" to "OTHER", "is_enabled" to true, "habit_id" to habitId))
            upsert("tracked_app", mapOf("id" to "a2", "package_name" to "exe:mihon.exe", "label" to "Mihon", "category" to "MANGA", "is_enabled" to true))
        }
        val collector = ProcessCollector(FakeProbe(), ingest, sql, { now })
        val snap = ProcessSnapshot(listOf(RunningProcess(5, "Obsidian.exe", null), RunningProcess(6, "mihon.exe", null)), emptyList(), 5, 0)
        collector.tick(snap); now += 15_000; collector.tick(snap)
        assertTrue(!collector.gameRunning)
        val kinds = sql.query("SELECT kind, habit_id, app_id FROM activity_session ORDER BY kind") { listOf(it.string(0), it.string(1), it.string(2)) }
        assertEquals(listOf(listOf<String?>("APP", null, "a2"), listOf<String?>("HABIT", habitId, null)), kinds)
    }

    @Test
    fun recognizedGameIsNotCountedTwiceAndSharedLauncherIsIgnored() {
        val sql = JdbcSqlPort.withSchema()
        val writer = SyncWriter(sql, DeviceIdentity.load(sql) { 1L }) { 1L }
        val ingest = Ingest(sql, writer, FixedOffsetClock(0) { 1L })
        val silver = ingest.ensureGame(app.yearbook.ingest.GameKey("Silver Palace"))
        val petit = ingest.ensureGame(app.yearbook.ingest.GameKey("Petit Planet"))
        writer.write {
            upsert("tracked_app", mapOf("id" to "a1", "package_name" to "exe:silverpalaceclient-win64-shipping.exe", "label" to "Silver Palace", "category" to "GAME", "is_enabled" to true, "game_id" to silver))
            upsert("tracked_app", mapOf("id" to "a2", "package_name" to "exe:launcher.exe", "label" to "Petit Planet", "category" to "GAME", "is_enabled" to true, "game_id" to petit))
        }
        val collector = ProcessCollector(FakeProbe(), ingest, sql, { 1L })
        collector.tick(ProcessSnapshot(
            listOf(RunningProcess(1, "Launcher.exe", null), RunningProcess(2, "SilverPalaceClient.exe", null), RunningProcess(3, "SilverPalaceClient-Win64-Shipping.exe", null)),
            listOf(WindowInfo(3, "SilverPalace  ")), 3, 0,
        ))
        assertEquals(listOf(silver), sql.query("SELECT game_id FROM activity_session") { it.string(0)!! })
    }
}
