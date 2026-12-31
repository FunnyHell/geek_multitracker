package app.yearbook.daemon

import app.yearbook.auth.CredentialVault
import app.yearbook.core.Hashing
import app.yearbook.core.toHex
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.aSocket
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.toKString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.readString
import kotlinx.io.writeString

/** Файловые операции через kotlinx-io: одинаково на Windows и Linux. */
object Files {
    fun read(path: String): String? = runCatching {
        SystemFileSystem.source(Path(path)).buffered().use { it.readString() }
    }.getOrNull()

    fun readBytes(path: String): ByteArray? = runCatching {
        SystemFileSystem.source(Path(path)).buffered().use { it.readByteArray() }
    }.getOrNull()

    fun write(path: String, text: String) = writeBytes(path, text.encodeToByteArray())

    fun writeBytes(path: String, bytes: ByteArray) {
        Path(path).parent?.let { SystemFileSystem.createDirectories(it) }
        SystemFileSystem.sink(Path(path)).buffered().use { it.write(bytes) }
    }

    fun createDirs(path: String) = SystemFileSystem.createDirectories(Path(path))

    fun delete(path: String) = runCatching { SystemFileSystem.delete(Path(path), mustExist = false) }.let { }

    fun exists(path: String) = SystemFileSystem.exists(Path(path))

    fun list(dir: String): List<String> = runCatching { SystemFileSystem.list(Path(dir)).map { it.name } }.getOrDefault(emptyList())
}

/**
 * Адрес этого компьютера в LAN: «подключение» UDP-сокета к внешнему адресу не отправляет пакетов,
 * но заставляет ОС выбрать исходящий интерфейс — его адрес и нужен для ссылки сопряжения.
 */
fun detectLocalIpv4(): String? = runCatching {
    runBlocking(Dispatchers.IO) {
        SelectorManager(Dispatchers.IO).use { selector ->
            aSocket(selector).udp().connect(InetSocketAddress("192.0.2.1", 9)).use { socket ->
                (socket.localAddress as? InetSocketAddress)?.hostname?.takeIf { it != "0.0.0.0" }
            }
        }
    }
}.getOrNull()


/**
 * Хранилище секретов в файлах `vault/<sha1(ключ)>`. Сами байты шифрует [protect]/[unprotect]
 * платформы: DPAPI на Windows; на Linux — без шифрования, но с правами 0600 (как ~/.netrc, rclone и т. п.).
 */
class FileVault(
    private val dir: String,
    private val protect: (ByteArray) -> ByteArray,
    private val unprotect: (ByteArray) -> ByteArray?,
    /** Запись файла с секретом; на Linux — сразу с правами 0600 ([writePrivate]). */
    private val write: (String, ByteArray) -> Unit = Files::writeBytes,
) : CredentialVault {
    private fun file(key: String) = "$dir/${Hashing.sha1(key.encodeToByteArray()).toHex()}"

    override fun load(key: String): ByteArray? = Files.readBytes(file(key))?.let(unprotect)

    override fun save(key: String, value: ByteArray) {
        write(file(key), protect(value))
    }

    override fun delete(key: String) = Files.delete(file(key))
}
