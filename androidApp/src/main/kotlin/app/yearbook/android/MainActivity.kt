package app.yearbook.android

import app.yearbook.android.widget.refreshWidgets
import app.yearbook.ui.ExportFiles
import app.yearbook.ui.AppHints
import app.yearbook.Settings
import android.Manifest
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Settings as AndroidSettings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import app.yearbook.auth.Pkce
import app.yearbook.auth.PkcePair
import app.yearbook.collector.CollectorStatus
import app.yearbook.habits.RunningTimer
import app.yearbook.ui.AppViewModel
import app.yearbook.ui.InstalledApp
import app.yearbook.ui.Platform
import app.yearbook.ui.YearbookApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val app get() = application as YearbookApplication
    private val platform by lazy { AndroidPlatform(this) }
    private var vm: AppViewModel? = null

    /** Выбор файла через системный проводник (импорт Takeout). Регистрируется до onStart, как требует Activity Result API. */
    private var pickResult: kotlinx.coroutines.CompletableDeferred<android.net.Uri?>? = null
    private val picker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        pickResult?.complete(uri)
    }

    suspend fun pickDocument(types: Array<String>): android.net.Uri? {
        val d = kotlinx.coroutines.CompletableDeferred<android.net.Uri?>()
        pickResult = d
        picker.launch(types)
        return d.await()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val vm = ViewModelProvider(this, object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = AppViewModel(app.graph, platform) as T
        })[AppViewModel::class.java]
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        this.vm = vm
        setContent { YearbookApp(vm) }
        handleIntent(intent)
    }

    /** Тёмная ли тема самого приложения; null — ещё не известно. */
    var darkTheme: Boolean? = null

    fun applyBarIcons() {
        val dark = darkTheme ?: return
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // enableEdgeToEdge при повороте возвращает значки под системную тему — ставим свои после него.
        window.decorView.post(::applyBarIcons)
    }

    override fun onStart() {
        super.onStart()
        vm?.setVisible(true)
        // Пока приложение на экране, устройство принимает входящую синхронизацию в LAN.
        lifecycleScope.launch(Dispatchers.IO) { runCatching { app.sync.startServer() } }
        // И само обменивается с другими устройствами: сразу при открытии, потом раз в 5 минут, пока экран перед глазами.
        syncJob?.cancel()
        syncJob = lifecycleScope.launch(Dispatchers.IO) {
            app.autoSync()
            val power = getSystemService(android.os.PowerManager::class.java)
            while (true) {
                delay(5 * 60_000L)
                if (!power.isPowerSaveMode) app.autoSync()
            }
        }
        // Сбор из сервисов — если последний был давно.
        CollectWorker.runIfStale(this)
    }

    private var syncJob: kotlinx.coroutines.Job? = null

    override fun onStop() {
        super.onStop()
        syncJob?.cancel()
        app.sync.stopServer()
        // Свёрнутое приложение не тикает часами интерфейса и не держит сервер — батарея не тратится.
        vm?.setVisible(false)
        lifecycleScope.launch { refreshWidgets(this@MainActivity) }
        // Отмеченное сейчас уходит на другие устройства сразу, а не через час.
        lifecycleScope.launch(Dispatchers.IO) { if (app.sync.hasUnsent()) SyncWorker.enqueue(applicationContext) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val uri = intent?.data ?: return
        when (uri.host) {
            "oauth" -> platform.onOAuthRedirect(uri)
            "pair" -> lifecycleScope.launch { platform.pairWith(uri.toString()) }
            "relay" -> lifecycleScope.launch(Dispatchers.IO) { app.graph.settings[Settings.RELAY_URI] = uri.toString() }
        }
    }
}

/** Реализация платформенных действий для Android. */
class AndroidPlatform(private val activity: MainActivity) : Platform {
    private val app get() = activity.application as YearbookApplication
    override val isDesktop = false

    /** Тема приложения может отличаться от системной: значки статус-бара и жестов подстраиваем под неё. */
    override fun onThemeColors(background: Int, onBackground: Int, dark: Boolean) {
        activity.darkTheme = dark
        activity.applyBarIcons()
    }

    override val supportsDynamicColors: Boolean get() = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S

    override fun dynamicColors(dark: Boolean): androidx.compose.material3.ColorScheme? =
        if (!supportsDynamicColors) null
        else if (dark) androidx.compose.material3.dynamicDarkColorScheme(activity)
        else androidx.compose.material3.dynamicLightColorScheme(activity)
    private val status = MutableStateFlow<Map<String, CollectorStatus>>(emptyMap())
    override val collectorStatus: StateFlow<Map<String, CollectorStatus>> = status

    private companion object {
        /** Общий для всех экземпляров: пока открыт браузер, система может пересоздать окно, и ответ придёт уже новому. */
        var pendingLogin: Triple<String, PkcePair, CompletableDeferred<String>>? = null
    }

    override fun openUrl(url: String) = activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    override fun copyToClipboard(text: String) {
        activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Yearbook", text))
    }

    override fun shareText(title: String, text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, title).putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, title))
    }

    override suspend fun login(provider: String): Result<Unit> = runCatching {
        val p = when (provider) {
            "spotify" -> app.graph.spotifyProvider()
            "mal" -> app.graph.malProvider()
            else -> null
        } ?: error("Сначала укажите Client ID")
        val pkce = Pkce.generate(p.challengeMethod)
        val code = CompletableDeferred<String>()
        pendingLogin = Triple(provider, pkce, code)
        openUrl(Pkce.authorizationUrl(p, pkce))
        val authCode = code.await()
        withContext(Dispatchers.IO) { app.graph.tokens(p).exchange(authCode, pkce) }
        Unit
    }

    fun onOAuthRedirect(uri: Uri) {
        val (provider, pkce, deferred) = pendingLogin ?: return
        if (uri.lastPathSegment != provider) return
        Pkce.parseRedirect(uri.toString(), pkce.state).fold({ deferred.complete(it) }, { deferred.completeExceptionally(it) })
        pendingLogin = null
    }

    override fun onTimersChanged(running: List<RunningTimer>) {
        TimerService.sync(activity, running)
        activity.lifecycleScope.launch { refreshWidgets(activity) }
    }

    override val hasUsageAccess: Boolean
        get() {
            val ops = activity.getSystemService(AppOpsManager::class.java)
            return ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), activity.packageName) == AppOpsManager.MODE_ALLOWED
        }

    override fun requestUsageAccess() = activity.startActivity(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS))
    override val hasMediaAccess: Boolean get() = MediaListener.enabled(activity)
    /** Android/data/<пакет>/files/backups — переживает очистку кэша, видно с ПК по USB. */
    override val backupDir: String? get() = activity.getExternalFilesDir("backups")?.apply { mkdirs() }?.absolutePath
    override fun deleteFile(path: String) { java.io.File(path).delete() }
    override suspend fun pickTextFile(title: String, extension: String): String? {
        val uri = activity.pickDocument(arrayOf("application/json", "text/*", "*/*")) ?: return null
        return withContext(Dispatchers.IO) { activity.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } }
    }
    override suspend fun pickExport(title: String): List<String> {
        val uri = activity.pickDocument(arrayOf("application/zip", "application/json", "*/*")) ?: return emptyList()
        return withContext(Dispatchers.IO) {
            val resolver = activity.contentResolver
            // У ссылки проводника имени файла может не быть, поэтому архив узнаём по первым байтам.
            val zip = resolver.openInputStream(uri)?.use { it.read() == 'P'.code && it.read() == 'K'.code } == true
            resolver.openInputStream(uri)?.use { ExportFiles.read(if (zip) "export.zip" else "export.json", it) }.orEmpty()
        }
    }
    override fun requestMediaAccess() = activity.startActivity(Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS"))

    override suspend fun syncNow(): String = withContext(Dispatchers.IO) { app.sync.syncAll() }

    override suspend fun pairingLink(): String? = withContext(Dispatchers.IO) { app.sync.createPairingLink() }

    override suspend fun pairWith(uri: String): Result<String> = withContext(Dispatchers.IO) { runCatching { app.sync.pairWith(uri) } }

    override fun userFunFactsJson(): String? =
        activity.getExternalFilesDir(null)?.resolve("equivalents.json")?.takeIf { it.exists() }?.readText()

    override fun reloadCollectors() = CollectWorker.runNow(activity)

    /** Запускаемые приложения; игры — по системной категории (ApplicationInfo.CATEGORY_GAME). */
    override suspend fun installedApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = activity.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // Перегрузка с ResolveInfoFlags есть только с API 33, minSdk = 30.
        @Suppress("DEPRECATION")
        pm.queryIntentActivities(launcher, 0)
            .map { it.activityInfo.applicationInfo }
            .distinctBy { it.packageName }
            .filter { it.packageName != activity.packageName }
            .map {
                val label = pm.getApplicationLabel(it).toString()
                InstalledApp(it.packageName, label, it.category == ApplicationInfo.CATEGORY_GAME, AppHints.isManga(it.packageName, label))
            }
    }
}
