package app.yearbook.apps

/**
 * Ключ программы для списков «уже видели»: без версии, разрядности и регистра, чтобы обновление
 * («Audacity 3.7.3» → «Audacity 3.7.4») не считалось новой программой.
 */
object AppNames {
    private val version = Regex("""\bv?\d+(\.\d+)+[a-z0-9.\-]*\b""")
    private val noise = Regex("""\((x64|x86|64-bit|32-bit|64 bit|32 bit|amd64|arm64|remove only|user|machine)[^)]*\)|\b(x64|x86|64-bit|32-bit|amd64)\b""")

    fun key(name: String): String = name.lowercase()
        .replace(noise, " ")
        .replace(version, " ")
        .replace(Regex("""\(\s*\)"""), " ")
        .replace(Regex("""[\s\-–_]+"""), " ")
        .trim()
}
