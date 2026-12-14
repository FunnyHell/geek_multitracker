import java.net.HttpURLConnection
import java.net.URI
import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlinMultiplatform)
    alias(libs.plugins.composeCompiler)
    alias(libs.plugins.composeMultiplatform)
    alias(libs.plugins.androidMultiplatformLibrary)
}

kotlin {
    android {
        namespace = "app.yearbook.ui"
        compileSdk {
            version = release(37) { minorApiLevel = 1 }
        }
        minSdk = 30
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        androidResources { enable = true }
    }
    jvm("desktop") {
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
    }

    compilerOptions {
        optIn.add("kotlin.time.ExperimentalTime")
        optIn.add("androidx.compose.material3.ExperimentalMaterial3Api")
        optIn.add("androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi")
    }

    sourceSets {
        commonMain.dependencies {
            implementation(project(":shared"))
            implementation(libs.compose.runtime)
            implementation(libs.compose.foundation)
            implementation(libs.compose.ui)
            implementation(libs.compose.material3)
            implementation(libs.compose.components.resources)
            implementation(libs.compose.material3.adaptive)
            implementation(libs.compose.material3.adaptive.layout)
            implementation(libs.compose.material3.adaptive.navigation)
            implementation(libs.compose.material3.navigation.suite)
            implementation(libs.lifecycle.viewmodel.compose)
            implementation(libs.lifecycle.runtime.compose)
            implementation(libs.navigationevent.compose)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        androidMain.dependencies {
            implementation(libs.androidx.activity.compose)
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation(libs.kotlinx.coroutines.swing)
                implementation(libs.jna)
            }
        }
    }
}

// Нативный демон едет внутри дистрибутива UI (app/resources): UI запускает его, демон — UI.
val hostIsWindows = System.getProperty("os.name").lowercase().contains("win")
val daemonLinkTask = if (hostIsWindows) ":desktopDaemon:linkReleaseExecutableMingwX64" else ":desktopDaemon:linkReleaseExecutableLinuxX64"
val daemonBinDir = rootProject.layout.projectDirectory.dir(
    if (hostIsWindows) "desktopDaemon/build/bin/mingwX64/releaseExecutable" else "desktopDaemon/build/bin/linuxX64/releaseExecutable",
)
val daemonResources = layout.buildDirectory.dir("daemonResources")
val bundleDaemon by tasks.registering(Sync::class) {
    dependsOn(daemonLinkTask)
    from(daemonBinDir) { include("yearbook-daemon*") ; exclude("*.pdb") }
    into(daemonResources.map { it.dir(if (hostIsWindows) "windows" else "linux") })
}
tasks.matching { it.name == "prepareAppResources" }.configureEach { dependsOn(bundleDaemon) }

compose.desktop {
    application {
        mainClass = "app.yearbook.ui.desktop.MainKt"
        jvmArgs += listOf("-XX:+UseSerialGC", "-XX:MaxRAMPercentage=25", "-Xss512k", "-XX:TieredStopAtLevel=1")
        nativeDistributions {
            // Сборка — в build/compose/out, а запускается установленная копия (installDesktop):
            // работающее приложение не блокирует следующую сборку.
            outputBaseDir.set(layout.buildDirectory.dir("compose/out"))
            appResourcesRootDir.set(daemonResources)
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.AppImage)
            packageName = "yearbook-ui"
            // CI передаёт версию из тега; суффикс «-ci.N» пакеты не принимают, поэтому он отрезается.
            val release = providers.gradleProperty("yearbook.versionName").orNull?.substringBefore('-') ?: "1.0.0"
            packageVersion = release
            description = "Yearbook - personal activity tracker and year in review" // MSI (WiX) не принимает кириллицу в описании
            modules("java.instrument", "java.management", "java.net.http", "java.sql", "jdk.unsupported")
            windows {
                menuGroup = "Yearbook"; upgradeUuid = "5b6d1a3e-2f7c-4e0a-9a51-7d7c4d8f2b10"
                iconFile.set(project.file("icons/yearbook.ico"))
                // MSI знает только три числа, а обновление поверх сравнивает их: 1.0.6.1 → 1.0.601, 1.0.7 → 1.0.700.
                msiPackageVersion = release.split('.').map { it.toInt() }.let { v ->
                    "${v[0]}.${v[1]}.${v.getOrElse(2) { 0 } * 100 + v.getOrElse(3) { 0 }}"
                }
            }
            linux { packageName = "yearbook-ui"; iconFile.set(project.file("icons/yearbook.png")) }
        }
        buildTypes.release.proguard { isEnabled.set(true); configurationFiles.from(project.file("proguard-desktop.pro")) }
    }
}

/**
 * Установка/обновление на этом ПК: %LOCALAPPDATA%\Programs\Yearbook (Linux: ~/.local/share/yearbook-app)
 * и ярлык в меню «Пуск». Данные и настройки лежат отдельно (%LOCALAPPDATA%\Yearbook) и не трогаются.
 * Перед копированием штатно закрывает работающий демон; если окно приложения открыто — просит его закрыть.
 */
tasks.register("installDesktop") {
    group = "distribution"
    dependsOn("createDistributable")
    notCompatibleWithConfigurationCache("одноразовое действие установки на этом ПК")
    val windows = System.getProperty("os.name").startsWith("Windows")
    val home = System.getProperty("user.home")
    val local = System.getenv("LOCALAPPDATA") ?: "$home/.local/share"
    val target = if (windows) File(local, "Programs/Yearbook") else File(home, ".local/share/yearbook-app")
    val source = layout.buildDirectory.dir("compose/out/main/app/yearbook-ui")
    val lock = if (windows) File(local, "Yearbook/daemon.lock") else File(home, ".local/share/yearbook/daemon.lock")
    doLast {
        // 1) Штатно закрыть демон (порт и токен — в daemon.lock: "<pid> <port> <token>").
        lock.takeIf { it.exists() }?.readText()?.trim()?.split(" ")?.takeIf { it.size >= 3 }?.let { (_, port, token) ->
            runCatching {
                val c = URI("http://127.0.0.1:$port/quit").toURL().openConnection() as HttpURLConnection
                c.requestMethod = "POST"; c.setRequestProperty("X-Yearbook-Token", token); c.connectTimeout = 2000; c.readTimeout = 3000
                c.doOutput = true; c.outputStream.close(); c.responseCode
                Thread.sleep(2500)
            }
        }
        // 2) Скопировать новую версию.
        val src = source.get().asFile
        try {
            target.mkdirs()
            target.listFiles()?.forEach { if (!it.deleteRecursively()) throw GradleException("занят файл: $it") }
            src.copyRecursively(target, overwrite = true)
        } catch (e: Exception) {
            throw GradleException("Не удалось обновить ${target}: закройте окно Yearbook и запустите установку ещё раз (${e.message})")
        }
        // 3) Ярлык в меню «Пуск».
        if (windows) {
            val lnk = File(System.getenv("APPDATA"), "Microsoft/Windows/Start Menu/Programs/Yearbook.lnk")
            val exe = File(target, "yearbook-ui.exe")
            val ps = "\$s=(New-Object -ComObject WScript.Shell).CreateShortcut('${lnk.path}'); \$s.TargetPath='${exe.path}'; " +
                "\$s.WorkingDirectory='${target.path}'; \$s.Save()"
            providers.exec { commandLine("powershell", "-NoProfile", "-NonInteractive", "-Command", ps) }.result.get()
        }
        println("Yearbook установлен: ${target}")
    }
}
