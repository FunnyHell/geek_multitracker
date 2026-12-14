package app.yearbook.ui.desktop

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InstalledAppsScannerTest {

    @Test
    fun findsGameBehindItsLauncher() {
        val root = Files.createTempDirectory("yearbook-apps").toFile()
        fun touch(path: String) = File(root, path).apply { parentFile.mkdirs(); writeText("") }
        try {
            touch("Launcher.exe")
            touch("Silver Palace/SilverPalaceClient.exe")
            touch("Silver Palace/SilverPalace/Binaries/Win64/AntiCheatExpert/ACE-Setup64.exe")
            touch("Silver Palace/SilverPalace/Binaries/Win64/SilverPalaceClient-Win64-Shipping.exe")
            touch("games/Petit Planet Game/PetitPlanet.exe")
            touch("games/Petit Planet Game/PetitPlanet_Data/Plugins/crashreport.exe")
            assertEquals("SilverPalaceClient-Win64-Shipping.exe", InstalledAppsScanner.findGame(root, "Silver Palace")?.name)
            assertEquals("PetitPlanet.exe", InstalledAppsScanner.findGame(root, "Petit Planet")?.name)
            assertNull(InstalledAppsScanner.findGame(root, "HoYoPlay"), "сам лаунчер — не игра")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun runningProgramsAreListedWithoutSystemWindows() {
        val t = "\t"
        val found = InstalledAppsScanner.running(listOf(
            "@run${t}SomeGame-Win64-Shipping${t}Some Game  $t$t",
            "@run${t}Telegram${t}Чат с другом${t}D:\\Telegram\\Telegram.exe${t}Telegram Desktop",
            "@run${t}SystemSettings${t}Настройки${t}C:\\Windows\\x.exe$t",
            "@run${t}Launcher${t}Игра$t$t",
        ))
        assertEquals(listOf("Some Game" to true, "Telegram Desktop" to false), found.map { it.label to it.isGame })
        assertEquals("exe:somegame-win64-shipping.exe", found[0].packageName)
    }

    /** Список программ этого компьютера: YEARBOOK_SCAN=1. */
    @Test
    fun printRealList() {
        if (System.getenv("YEARBOOK_SCAN") == null) return
        InstalledAppsScanner.scan().filter { it.isGame || it.running }.forEach { println("$it") }
    }
}
