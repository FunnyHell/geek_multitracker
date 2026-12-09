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
            appResourcesRootDir.set(daemonResources)
            targetFormats(TargetFormat.Msi, TargetFormat.Deb, TargetFormat.Rpm, TargetFormat.AppImage)
            packageName = "yearbook-ui"
            packageVersion = "1.0.0"
            description = "Yearbook — персональный трекер активности и итоги года"
            modules("java.instrument", "java.management", "java.net.http", "java.sql", "jdk.unsupported")
            windows { menuGroup = "Yearbook"; upgradeUuid = "5b6d1a3e-2f7c-4e0a-9a51-7d7c4d8f2b10" }
            linux { packageName = "yearbook-ui" }
        }
        buildTypes.release.proguard { isEnabled.set(true); configurationFiles.from(project.file("proguard-desktop.pro")) }
    }
}
