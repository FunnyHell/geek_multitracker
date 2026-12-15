package app.yearbook.android

import app.yearbook.log.Log
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.Configuration as WorkConfiguration
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import app.yearbook.AppGraph
import app.yearbook.DeviceProfile
import app.yearbook.SystemClock
import app.yearbook.auth.CredentialVault
import app.yearbook.db.DriverFactory
import app.yearbook.sync.DeviceRegistry
import app.yearbook.sync.transport.SyncCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.net.Inet4Address
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class YearbookApplication : Application(), WorkConfiguration.Provider {

    val graph: AppGraph by lazy {
        AppGraph(
            driver = DriverFactory(this).createDriver(),
            clock = SystemClock,
            vault = KeystoreVault(this),
            profile = DeviceProfile(
                name = "${Build.MANUFACTURER} ${Build.MODEL}",
                platform = "Android ${Build.VERSION.RELEASE}",
                formFactor = if (isTablet()) "tablet" else "phone",
                leasePriority = if (isTablet()) DeviceRegistry.PRIORITY_TABLET else DeviceRegistry.PRIORITY_PHONE,
            ),
            oauthRedirect = { "yearbook://oauth/$it" },
        ).also {
            it.connections.onChanged = { CollectWorker.runNow(this) }
            Log.verbose(it.settings.flag(app.yearbook.Settings.LOG_VERBOSE))
        }
    }

    val sync: SyncCoordinator by lazy { SyncCoordinator(graph, ::localIpv4) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Синхронизация с экрана: начатая доводится до конца, даже если приложение сразу свернули. */
    fun autoSync() { scope.launch { runCatching { sync.autoSync(maxAgeMs = 60_000) }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; Log.w("sync", "автосинхронизация", it) } } }

    override val workManagerConfiguration: WorkConfiguration
        get() = WorkConfiguration.Builder().setMinimumLoggingLevel(android.util.Log.WARN).build()

    override fun onCreate() {
        super.onCreate()
        Log.start(
            filesDir.path, "android",
            "Android ${app.yearbook.BuiltInKeys.appVersion ?: "dev"}, ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
        // Падение пишется в журнал, а дальше — как обычно (системное окно «Приложение остановлено»).
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Log.fatal("crash", "необработанная ошибка в потоке ${t.name}", e)
            previous?.uncaughtException(t, e)
        }
        schedulePeriodicWork(this)
    }

    private fun isTablet(): Boolean = resources.configuration.smallestScreenWidthDp >= 600 ||
        (resources.configuration.screenLayout and Configuration.SCREENLAYOUT_SIZE_MASK) >= Configuration.SCREENLAYOUT_SIZE_LARGE

    /** IPv4 активной сети (Wi-Fi/Ethernet) для ссылки сопряжения. */
    fun localIpv4(): String? {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return null
        val props = cm.getLinkProperties(cm.activeNetwork) ?: return null
        return props.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }

    companion object {
        fun schedulePeriodicWork(context: Context) {
            val wm = WorkManager.getInstance(context)
            // Облачные API и синхронизация: только при сети; UsageStats — без ограничений.
            wm.enqueueUniquePeriodicWork(
                CollectWorker.NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<CollectWorker>(1, TimeUnit.HOURS, 15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
                    .build(),
            )
        }
    }
}

/**
 * Секреты (токены OAuth, ключи API) шифруются AES-GCM ключом из AndroidKeyStore и лежат в
 * SharedPreferences. Ключ неизвлекаем; бэкап приложения отключён (allowBackup=false).
 */
class KeystoreVault(context: Context) : CredentialVault {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    override fun load(key: String): ByteArray? {
        val stored = prefs.getString(key, null) ?: return null
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        return runCatching { cipher.doFinal(bytes, 12, bytes.size - 12) }.getOrNull()
    }

    override fun save(key: String, value: ByteArray) {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(value)
        prefs.edit().putString(key, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }

    override fun delete(key: String) { prefs.edit().remove(key).apply() }

    private companion object {
        const val ALIAS = "yearbook-vault"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
