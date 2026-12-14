package app.yearbook.collector.process

import app.yearbook.domain.GameMatchKind
import app.yearbook.domain.GamePlatform

/**
 * Встроенные пресеты. Хранятся в коде, а не в ресурсах: одинаково доступны на JVM и Kotlin/Native
 * без загрузчика ресурсов. Пользовательские правила из game_rule имеют приоритет (priority > 0).
 *
 * Форматы заголовков эмуляторов отличаются между версиями; при несовпадении пользователь добавляет
 * своё правило WINDOW_TITLE_REGEX — пресет при этом не нужно править.
 */
object Presets {

    private fun exe(id: String, title: String, vararg names: String) = names.map { name ->
        GameRule("preset:$id:$name", priority = -10, kind = GameMatchKind.PROCESS_NAME, pattern = name, gameTitle = title)
    }

    private fun path(id: String, title: String, glob: String) =
        GameRule("preset:$id", priority = -5, kind = GameMatchKind.PROCESS_PATH_GLOB, pattern = glob, gameTitle = title)

    val games: List<GameRule> = buildList {
        addAll(exe("genshin", "Genshin Impact", "GenshinImpact.exe", "YuanShen.exe"))
        addAll(exe("hsr", "Honkai: Star Rail", "StarRail.exe"))
        addAll(exe("zzz", "Zenless Zone Zero", "ZenlessZoneZero.exe"))
        addAll(exe("hi3", "Honkai Impact 3rd", "BH3.exe"))
        addAll(exe("petit", "Petit Planet", "PetitPlanet.exe"))
        // Античит прячет путь к файлу, поэтому только по имени. Первый exe живёт, пока идёт игра.
        addAll(exe("silver", "Silver Palace", "SilverPalaceClient-Win64-Shipping.exe", "SilverPalaceClient.exe"))
        // Wuthering Waves запускает типовой для Unreal "Client-Win64-Shipping.exe" — различаем по пути.
        add(path("wuwa", "Wuthering Waves", "**/Wuthering Waves*/**/Client-Win64-Shipping.exe"))
        add(path("pgr", "Punishing: Gray Raven", "**/Punishing Gray Raven*/**/PGR.exe"))
    }

    /**
     * Имя без примет: такой exe есть у десятка разных программ, и по нему не понять, что запущено.
     * Отслеживать его нельзя — время лаунчера одной игры досталось бы другой.
     */
    const val GENERIC_LAUNCHER = "launcher.exe"

    /** Процессы, которые никогда не считаются игрой (лаунчеры, оверлеи, служебные). */
    val ignored: Set<String> = setOf(
        "steam.exe", "steam", "steamwebhelper.exe", "steamwebhelper", "steamservice.exe", "gameoverlayui.exe",
        "unitycrashhandler64.exe", "unitycrashhandler32.exe", "crashreportclient.exe", "easyanticheat.exe",
        "easyanticheat_eos.exe", GENERIC_LAUNCHER, "hoyoplay.exe", "epicgameslauncher.exe", "explorer.exe",
        "wineserver", "wine64-preloader", "wine-preloader", "services.exe", "winedevice.exe", "plugplay.exe",
        "rpcss.exe", "conhost.exe", "start.exe",
    )

    /** Заголовок окна без игры: имя эмулятора, необязательная версия и служебный хвост через «|». */
    private fun idle(names: String) =
        Regex("""(?i)^($names)(\s+v?[\d.]+[\w.-]*)?(\s*\|\s*[\w.-]+)*$""")

    private val versionTail = Regex("""\s+v?\d+(\.\d+)+[\w.-]*""")
    private val fps = Regex("""\s*\|?\s*(FPS|VPS|Speed)\s*:?\s*[\d.]+%?""", RegexOption.IGNORE_CASE)

    val emulators: List<EmulatorPreset> = listOf(
        EmulatorPreset(
            id = "pcsx2", platform = GamePlatform.PS2,
            processNames = setOf("pcsx2-qt.exe", "pcsx2-qt", "pcsx2.exe", "pcsx2", "pcsx2-qtx64.exe", "pcsx2-qtx64-avx2.exe"),
            idleTitle = idle("pcsx2"),
            strip = listOf(Regex("""\s*\[[A-Z]{4}-\d{5}]"""), fps, Regex("""\s*\|.*$""")),
        ),
        EmulatorPreset(
            id = "rpcs3", platform = GamePlatform.PS3,
            processNames = setOf("rpcs3.exe", "rpcs3"),
            idleTitle = idle("rpcs3"),
            // "FPS: 30.00 | Vulkan | 0.0.34 | Demon's Souls [BLUS30443]" → последний сегмент.
            extract = Regex("""(?:.*\|\s*)?([^|]+)$"""),
            strip = listOf(Regex("""\s*\[[A-Z]{4}\d{5}]""")),
        ),
        EmulatorPreset(
            id = "duckstation", platform = GamePlatform.PS1,
            processNames = setOf(
                "duckstation-qt-x64-releaseltcg.exe", "duckstation-qt.exe", "duckstation-qt", "duckstation.exe", "duckstation",
            ),
            idleTitle = idle("duckstation"),
            strip = listOf(Regex("""\s*\[[A-Z]{4}-\d{5}]"""), fps),
        ),
        EmulatorPreset(
            id = "ryujinx", platform = GamePlatform.SWITCH,
            processNames = setOf("ryujinx.exe", "ryujinx", "ryujinx.ava.exe"),
            idleTitle = idle("ryujinx"),
            // "Ryujinx 1.1.1376 - Zelda: Tears of the Kingdom v1.2.1 (0100F2C0115B6000) (64-bit)"
            extract = Regex("""(?i)^ryujinx[^-]*-\s*(.+)$"""),
            strip = listOf(Regex("""\s*\([0-9A-F]{16}\)"""), Regex("""\s*\((64|32)-bit\)"""), versionTail),
        ),
        EmulatorPreset(
            id = "yuzu-family", platform = GamePlatform.SWITCH,
            processNames = setOf(
                "yuzu.exe", "yuzu", "suyu.exe", "suyu", "sudachi.exe", "sudachi", "citron.exe", "citron", "eden.exe", "eden",
            ),
            idleTitle = idle("yuzu|suyu|sudachi|citron|eden"),
            // "yuzu | 1734 | Game Title (64-bit) | v1.0.0 | NVIDIA"
            extract = Regex("""(?i)^(?:yuzu|suyu|sudachi|citron|eden)[^|]*\|(?:\s*[\w.-]+\s*\|)?\s*([^|]+)"""),
            strip = listOf(Regex("""\s*\((64|32)-bit\)"""), versionTail),
        ),
    )
}
